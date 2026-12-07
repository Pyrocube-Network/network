# Designs

Design documents for the core systems of the network, written **before** their code. Each system has
one folder, `docs/designs/<system>/`, whose `README.md` is the design. Other files (diagrams, a second
document for a large part) go in the same folder. Systems are written for **any game** of the network,
present or future: what a game needs that is its own (its content, its settings, the parts of a
system it turns on) is chosen by the game and recorded with the game's design, never written into a
system (principle 14).

A design is about *why*: the requirements, the decisions and the alternatives that lost. Once a system
is built, the documentation of how to use it goes where the rest of the user documentation is
(`docs/api/`), and the design stays here as the record of why it is the way it is.

## Games

The systems are shared by every game of the network; each game's design says which ones it relies on
and what is specific to it.

| Game | Module | What it is |
|---|---|---|
| Lobby | `lobby` | Where players arrive: the game selector, no profiles, no progression of its own. |
| Project Alpha | `alpha` | A skyblock built like a Minecraft modpack: islands, machines, multiblocks, magic, quests. |
| Project Beta | `beta` | An MMORPG: an open world, classes, dungeons for parties, guilds. |

A new game gets the next letter of the Greek alphabet (`gamma`, `delta`, ...) as module, server id
and game id.

## Designed systems

Grouped by layer. A system depends only on those above it or beside it, never on those below.

### Foundations

| System | Status | What it is |
|---|---|---|
| [Registry](registry/README.md) | Draft | Every kind of content the network adds (items, blocks, entities, mechanics, quests, data sections, ...) by string id. Frozen once the server starts; definitions are published for the web API. |
| [Storage](storage/README.md) | Draft | Player data in MongoDB: accounts, and the profiles and members a game chooses to have, one section per system, a lease so only one server writes a player, no loss when the database fails, an optional Valkey cache that can never serve old data. |
| [Network messaging](messaging/README.md) | Draft | Typed messages between servers and proxies over MongoDB change streams, request and reply, and presence (which server a player is on). |
| [Servers](servers/README.md) | Draft | Instances register themselves; the proxy discovers and routes to them; transfers, draining for deploys, and background jobs that run on exactly one server. |
| [Permissions and ranks](permissions/README.md) | Draft | Permission nodes, ranks with inheritance and expiry, grants stored outside sessions so staff and the store can change them live; one answer for game servers and the proxy. |

### Player experience

| System | Status | What it is |
|---|---|---|
| [Stats and combat](stats/README.md) | Draft | The stats (health, defense, strength, crit, mana, ...), where they come from, the damage formula, mana, kills and assists. Vanilla combat does not exist in Minestom. |
| [HUD](hud/README.md) | Draft | One owner for the action bar, sidebar, tab list, boss bars and titles, which every system writes through. |
| [Menus](menus/README.md) | Draft | Chest menus from layout strings, buttons, safe input slots, live refresh, and dialog screens with one-time answers. |
| [Commands](commands/README.md) | Draft | One framework for commands: an executor per kind of sender (players, the console), and a command, subcommand or syntax exists for a sender only if it has an executor for them; permission nodes, typed arguments, help and usage from the tree, rate limits, confirmations, audit. |
| [Placeholders](placeholders/README.md) | Draft | Values of a player in any text from content (`{skill:pyrocube:mining}`): typed, formatted one way, checked at start, inserted as plain text, with signals so text is drawn again only when a value changes. |
| [Holograms](holograms/README.md) | Draft | Text, items and blocks shown in the world with display entities: per-player content, paginated lists, clicks and hover that run actions; the placeholders shared with NPCs. |
| [Regions](regions/README.md) | Draft | Areas of a world with flags (PvP, building, abilities, entry, regenerating blocks), enter and leave events. |
| [Social](social/README.md) | Draft | Chat channels and filtering, private messages, friends, parties, invitations to shared profiles, privacy and ignoring. |
| [Resource pack](resource-pack/README.md) | Draft | One reproducible pack built from the repository, checked against the content, hosted by the web API, required at join. |

### Content

| System | Status | What it is |
|---|---|---|
| [Capabilities](capabilities/README.md) | Draft | Interfaces that blocks, items and entities expose and anything can find, like NeoForge's capabilities. Resources of any kind (energy, fluids, mana, ...) are data: registered types, held in named tanks, moved by one contract. |
| [Custom items](items/README.md) | Draft | Items defined in code or in data files, with rarity, stats, modifiers, abilities and stored resources. Identified by `pyrocube:id`, drawn from their definition. |
| [Mechanics and abilities](mechanics/README.md) | Draft | Reusable behaviours (teleport, projectile, heal, ...) with parameters, and the pipeline that runs an ability: trigger, cooldown, cost, event, run. |
| [Custom blocks and machines](blocks/README.md) | Draft | Server-decided breaking, drops, regenerating blocks, machines with offline progress, cables and pipes that move any resource and items. |
| [Mobs, spawning and loot](mobs/README.md) | Draft | Mob definitions with stats and AI presets, spawn zones, bosses, and the loot tables shared by mobs, blocks and fishing. |
| [Recipes and crafting](recipes/README.md) | Draft | Shaped, shapeless, machine and upgrade recipes, matched by item id, crafted in a server-driven grid, locked by unlocks. |
| [NPCs and dialogue](npcs/README.md) | Draft | NPCs as content placed in worlds, player skins, per-player visibility, dialogue trees built from quest conditions and rewards. |

### Progression and economy

| System | Status | What it is |
|---|---|---|
| [Quests and advancements](quests/README.md) | Draft | One per-player progression engine: quests with stages, objectives and rewards; advancements shown in the vanilla advancement screen. |
| [Skills and collections](skills/README.md) | Draft | XP and levels by activity, collections of gathered items with tiers, unlocks, leaderboards. |
| [Economy](economy/README.md) | Draft | One engine for every game: currencies of any number, virtual (purses, wallets) or physical (coin items), chosen by each game; the parts a game opens (trades, NPC shops, bank, auction house, bazaar); the mailbox, the ledger and duplicate detection. |
| [Islands](islands/README.md) | Draft | Worlds owned by a profile (islands in Project Alpha, and whatever another game builds from a template): one PUMP world per profile, stored in GridFS, hosted by one instance at a time through a lease, unloaded when empty. |

### Network edges

| System | Status | What it is |
|---|---|---|
| [Moderation](moderation/README.md) | Draft | Punishments with reason ladders, enforced at the proxy; reports, staff tools, inventory snapshots restored through the mailbox, the chat filter, the audit trail. |
| [Web API](web-api/README.md) | Draft | A public, read-only HTTP API for every game: players, profiles, inventories, quests, markets, and the definitions of the content. |

**Status:** *Proposed* when the need is known but nothing is designed, *Draft* while it is being
discussed, *Accepted* when it is agreed and can be built, *Implemented* when the code matches it,
*Superseded* (with a link) when another design replaces it.

### Suggested build order

Each step needs only the steps before it, and ends with something playable or testable. The
[Implementation plan](implementation-plan/README.md) details each step: the part of each system it builds first, what stands in
for a part that comes later, and what waits until a game needs it.

1. **Registry, storage, messaging, servers** (with the proxy plugin): players join, move between
   instances, keep their data.
2. **Permissions, commands, menus, HUD**: the plumbing every visible feature uses.
3. **Items, capabilities, stats, mechanics, regions**: holding, fighting with and using custom items in safe areas.
4. **Resource pack, blocks, machine recipes, mobs and loot**: something to fight and mine, and how it all looks.
5. **Placeholders, holograms, quests, skills, crafting, NPCs**: progression.
6. **Economy, social, islands**: trading and owned worlds, the loop of Project Alpha.
7. **Moderation, web API**: before opening to the public.

## How the systems fit together

```
  players' tools, websites                         players
            │ HTTPS                                    │
            ▼                                          ▼
  ┌──────────────────┐                     ┌──────────────────────┐  bans, routing, permissions
  │ web-api          │                     │ Velocity proxy       │──────────────────────┐
  │ (own process)    │                     │ + proxy plugin       │                      │
  └────────┬─────────┘                     └──────────┬───────────┘                      │
           │ reads (secondaries)                      │ connects players to ready        │
           │                                          │ instances found in `servers`     │
           ▼                                          ▼                                  ▼
  ┌──────────────────────────────────────────────────────────────────────────────────────────────┐
  │ MongoDB (replica set): player data, shared data, messages (change streams), GridFS           │
  │ Valkey (optional): a cache of saved members, peeks and API responses, never the truth        │
  └──────────────────────────────────────────────────────────────────────────────────────────────┘
           ▲ load at join, save in the background, publish definitions at start,
           │ messages, leases (players, islands, jobs)
  ┌────────┴─────────────────────────────────────────────────────────────────────────────────────┐
  │ a game server (lobby, alpha-1, alpha-2, beta-1, ...)                                          │
  │                                                                                               │
  │  registries ── items ── modifiers, stats ── combat ◄── mobs, loot tables                      │
  │      │           └── abilities ──► mechanics                                                  │
  │      ├── quests, skills, collections ── listen to events of items, combat, blocks, NPCs, ...  │
  │      ├── blocks, entities ──► worlds (PUMP; islands uploaded to GridFS)                        │
  │      ├── capabilities: resources and slots of blocks, items, entities ◄── cables, pipes       │
  │      ├── recipes, shops, auctions, mailbox ──► economy                                        │
  │      └── data sections ──► storage: every system keeps its player state in its own section    │
  │                                                                                               │
  │  HUD, menus, regions, chat: shared by every system on the server                              │
  └───────────────────────────────────────────────────────────────────────────────────────────────┘
```

## MongoDB collections

Every collection has one owning design; only it defines the document's shape.

| Collection | Owner | Written by |
|---|---|---|
| `players`, `profiles`, `members` | [storage](storage/README.md) | the server holding the player's lease; shared profile data by atomic operations |
| `resources`, `resource_changes` | [registry](registry/README.md) | servers at start |
| `network_flags` | [registry](registry/README.md#412-feature-flags) | staff commands; read by every server |
| `messages` | [messaging](messaging/README.md) | any server or proxy (TTL 5 minutes) |
| `servers`, `jobs`, `scaling`, `runs` | [servers](servers/README.md) | each server about itself; the job's lease holder; run results |
| `grants` | [permissions](permissions/README.md) | staff commands, the web store |
| `friends`, `requests`, `parties`, `chat_log`, `guilds`, `inbox`, `party_listings` | [social](social/README.md) | servers, with atomic operations |
| `wallets`, `ledger`, `mail`, `auctions`, `bazaar_orders`, `price_history`, `dupe_reports`, `economy_stats` | [economy](economy/README.md) | servers, in session-save transactions or atomic operations; jobs |
| `leaderboards`, `leaderboard_snapshots` | [skills](skills/README.md) | the leaderboard job |
| `islands`, `islands_history`, `island_visits`, GridFS `island_files` | [islands](islands/README.md) | the instance holding the island's lease |
| GridFS `resource_packs` | [resource pack](resource-pack/README.md) | the deploy |
| `punishments`, `reports`, `ip_links`, `snapshots`, `staff_actions`, `signals`, `evidence` | [moderation](moderation/README.md) | staff tools, the proxy, storage (snapshots) |
| `api_keys`, `api_usage` | [web API](web-api/README.md) | the web API |

**The rule behind the split:** data that only the player's own session changes is a section of their
documents; data that someone else changes while the player may be online (grants, friendships, mail,
auctions) has its own collection, so a session save can never overwrite it.

## Principles every design follows

These come from what the network already does (the [worlds api](../api/WORLDS.md), the
[PUMP format](../pump/README.md)) and from the decisions taken in the designs. A design that breaks
one says so and says why.

1. **The server is authoritative.** Nothing a client sends is trusted to say what something *is* or
   what it is worth. Data that decides gameplay is written by the server only, and checked where it
   comes back from the client (creative mode, for example, see
   [items §19](items/README.md#19-security)).
2. **Ids are strings, namespaced and forever.** Content is identified by an Adventure key
   (`pyrocube:flame_sword`) saved as a string, never by a number whose value depends on the order of
   registration. An id is unique within its registry in one game (two games can give one id two
   meanings); the few ids read by several games, saved in the account or sent between them, are
   unique across the network. Once saved, an id is never renamed or reused for something else. See
   [registry §4.4](registry/README.md#44-ids).
3. **Unknown data is kept, never destroyed.** What a server does not understand (a removed plugin,
   content of another server, a newer version) is stored back unchanged, so it works again when its
   code is back. PUMP already does it for block handlers and entities, items do it for unknown ids,
   storage does it for unknown sections.
4. **Definitions in code or data files, state in saved data.** A definition (what a flame sword is)
   is one immutable object shared by every thread. The state of one instance (the roll of this
   sword, the progress of this quest) lives in the data that is saved with it, never in the
   definition.
5. **Register before anything loads.** Content, handlers, codecs and data sections are registered in
   `PyroServer.onInitialize`. The registries are frozen before the server listens.
6. **One server, one process.** Every server and every instance of a game is a separate JVM. Static
   state is per process, and each server registers only the content it uses.
7. **Servers compile against `core:api` only.** The public types of a system go in `core:api`. If
   its implementation needs more (MongoDB, PUMP), it is in `core:internal` and found at runtime with
   a `ServiceLoader`, as `WorldService` is.
8. **Any thread, unless documented.** Public methods are thread safe. Code that runs on a tick thread
   never blocks on the disk or the network: it uses the `...Async` methods.
9. **Player data lives in MongoDB; worlds live in PUMP.** What follows a player across servers
   (profiles, inventories, quests) is in MongoDB. Blocks, chunks and what is placed in a world stay
   in PUMP files. Worlds that move between instances (islands) are PUMP files uploaded to GridFS
   ([islands §4.2](islands/README.md#42-files-in-gridfs)).
10. **Gameplay never waits for the database.** A player's data is loaded before they spawn, changed
    in memory while they play, and saved in the background.
11. **One writer per player.** Only the server that holds a player's lease writes that player's
    data ([storage §5.1](storage/README.md#51-the-lease)). Others deliver through the mailbox
    ([economy §4.7](economy/README.md#47-mailbox)) or their own collections.
12. **What is public is a contract.** The web API serves an explicit, versioned shape, built from
    allow-lists, never raw documents, and it respects each player's API settings.
13. **Messages are notifications, storage is the truth.** A lost message may delay something, never
    lose it ([messaging §2](messaging/README.md#2-requirements)).
14. **Systems are for any game.** No system names a game, a game's content or a game's mode. A system
    offers mechanisms and parts; each game declares its content, chooses the parts it opens and sets
    their values in `onInitialize` and its content files, and its design records those choices. Lists of
    values in a design (rarities, skills, stats, currencies, bank tiers) are examples or defaults, not
    the network's fixed list. The test: a new game must be possible without changing a system's
    code.

## Writing a design

Use the sections of the existing designs, so every design can be read the same way:

1. **Status line**: status, date, what the design depends on, where its code will live.
2. **Purpose**: the problem, in a paragraph.
3. **Requirements**: numbered (`R1`, `I1`, ...), so decisions can cite them.
4. **Non-goals**: what this design deliberately does not do, and who does it instead.
5. **Design**: the decisions, each with its reason.
6. **Alternatives considered**: what was rejected and why.
7. **Open questions**: what must be answered before or while it is built.
8. **Testing plan**: what the tests must prove.

Code in a design is a sketch of the api, to make the decisions concrete. It is not the
implementation, and names can change when it is built.

**Not designed yet**, to come when the games need them: classes of Project Beta, dungeon content on top
of runs ([servers §4.11](servers/README.md#411-runs)), a large storage network for islands, and
client-side anti-cheat.
