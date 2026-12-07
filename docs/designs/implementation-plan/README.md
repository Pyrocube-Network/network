# Implementation plan

**Status:** Draft, 2026-12-07. **Covers:** every design of [the index](../README.md), and details
its [suggested build order](../README.md#suggested-build-order).

## 1. Purpose

The designs describe 27 systems in about 10,000 lines. All of them are *Draft*, and none is in the
code yet: today there is `PyroServer`, the console and the worlds api over PUMP. Built one whole
design at a time, the first playable loop would come after the bazaar, the pets and the cutscenes.

This plan says in which order the systems are built, which part of each comes first (its **first
slice**), what stands in for a missing part until it exists, and what waits until a game asks for it.
The designs stay the target: the plan never changes what a system does, only when each part of it is
written.

## 2. Where the code starts

| Exists | Not yet |
|---|---|
| `PyroServer`: environment, Velocity forwarding, lifecycle hooks, the built-in console commands | anything shared between servers: no MongoDB, no proxy code |
| the console (JLine, completion), `Log` | registries, player data, content of any kind |
| the worlds api over PUMP; `BlockHandler`s and `EntityCodec`s saved with their chunk | tests of the game servers |
| `lobby`, `alpha`, `beta`, `sandbox`: one flat world each | |
| `proxy-plugin`: an empty Velocity plugin | |

## 3. How the plan works

1. **Phases that end with something to try.** Each phase ends with a milestone played in `sandbox`,
   or across servers with `runNetworkDev`, and with the tests of what it built, taken from the testing
   plan of each design.
2. **Slices, not whole designs.** A phase builds the first slice of each system it touches: what its
   milestone and the later phases need. The rest of each design is listed in §7 with what pulls it in:
   a game's content, a measurement, or opening to the public. Principle 14 already says a game opens
   the parts of a system it uses; a part that no game opens yet is not built yet.
3. **Accept, then build.** When a phase starts, its designs answer the open questions that block their
   slice (§6, with the design's default when nobody decides) and move to *Accepted*. A design is
   *Implemented* when everything in it is built except what §7 still lists.
4. **Content follows its system.** A game's items, mobs or quests are written in its module as soon as
   their system exists. Real content is the best test of a slice.
5. **Documentation lands with the code.** Each system gets its user documentation in `docs/api/`, like
   `WORLDS.md`, with its examples compiled by a test, and its row in `docs/ARCHITECTURE.md`.

## 4. Decisions for every phase

| Decision | Why |
|---|---|
| **New libraries:** `org.mongodb:mongodb-driver-sync` in `core:internal`, `proxy-plugin` and `web-api`; `redis.clients:jedis` only if the cache is built (§7.3). Nothing else: HTTP is the JDK's `HttpServer` (metrics, the development pack, the web API), JSON and BSON go through Minestom codecs and the driver, and the Prometheus text format is written by hand. | What the designs ask for ([storage §9](../storage/README.md#9-where-the-code-lives), [web API §4](../web-api/README.md#4-architecture)). Every library is one more thing to update and shade. |
| **One `ServiceLoader` seam per system that talks to MongoDB** (storage, messaging, servers, permissions, then economy, social, islands, moderation), like `WorldService`. Systems with nothing to hide are plain classes in `core:api`. | [Principle 7](../README.md#principles-every-design-follows). |
| **In memory without `MONGO_URI`** in development: player data, messages (delivered in the process), grants, the server list. `runServer` keeps working without a database. Several servers at once need a shared MongoDB: the single-node replica set of [storage §8](../storage/README.md#8-configuration). | Storage S10. |
| **Tests** run against the in-memory implementations. Tests that need a real replica set are tagged `mongo` and run by a `mongoTest` task with `MONGO_URI` set, like `perfTest`; `test` leaves them out. Tests with players use Minestom's test harness (`net.minestom:testing`) if it is published for the version in use, otherwise the bare `MinecraftServer.init()` the PUMP loader tests already use. Testcontainers waits for a CI. | `./gradlew test` keeps working with nothing installed. |
| **Contracts:** documents read by modules that cannot share code (the proxy plugin, the web API) have example documents in a `contracts/` folder at the root, read by the tests of both sides. | [Messaging §4.6](../messaging/README.md#46-the-proxy), [web API §12](../web-api/README.md#12-where-the-code-lives). |
| **The proxy plugin stops depending on `core:api`** and bundles the MongoDB driver. | It reads documents, never Minestom types ([messaging §4.6](../messaging/README.md#46-the-proxy)). |
| **One development switch:** `runServer` sets `PYRO_DEV=true` next to `minestom.development`, and `PyroServer` answers both with one `development()`. Development commands, editors and reloads exist only then. | The designs use both names; code asks one place. |

## 5. Phases

| Phase | Systems (first slices) | Milestone |
|---|---|---|
| [1. Foundations](#51-phase-1-foundations) | registry, storage, messaging, servers and the proxy | players join through the proxy, move between servers and keep their data |
| [2. Plumbing](#52-phase-2-plumbing) | permissions, commands, menus, HUD | the lobby's game selector; ranks applied live |
| [3. Items and combat](#53-phase-3-items-and-combat) | regions, stats, capabilities (items), items, mechanics, popups | a sword from a data file, with an ability, in a PvP area |
| [4. World content](#54-phase-4-world-content) | resource pack, tags, blocks, capabilities (blocks), machine recipes, mailbox, mobs and loot | mine, fight and run machines, with the network's pack |
| [5. Progression](#55-phase-5-progression) | placeholders, holograms, quests, skills, crafting, NPCs | an NPC gives a quest whose XP unlocks a recipe |
| [6. The alpha loop](#56-phase-6-the-alpha-loop) | profiles, jobs, economy, social, islands | island, machines, co-op, trades, on two instances |
| [7. Before the public](#57-phase-7-before-the-public) | moderation, web API, operations | deploys without kicks, bans, restores, the public API |

Each step of a phase needs only the steps above it, so the checkboxes are also the order.

### 5.1 Phase 1: Foundations

**Goal:** a player joins through the proxy, lands in a lobby, is moved to another server, and their
data is there, written by one server at a time.

- [ ] **Registry** ([registry](../registry/README.md)): `PyroRegistry`, `PyroRegistries` (`create`,
  `createNetwork`, `all`, `game`), `NetworkWide`, `Validated` and `Problems`; freezing and validating
  in `PyroServer.start()` after `onInitialize` ([§4.5](../registry/README.md#45-lifecycle),
  [§4.6](../registry/README.md#46-validation)); the `blocks` and `entities` registries, which register
  `BlockHandler`s with Minestom and give their `EntityCodec`s to every world opened afterwards
  ([§4.3](../registry/README.md#43-the-registries-of-the-network)).
- [ ] **Content files:** one loader every data-driven system uses: every JSON file of a
  `content/<folder>` in the jar, decoded with the system's Minestom codec through `Transcoder.JSON`,
  every problem reported with its file and path, all of them before the start fails
  ([registry §4.6](../registry/README.md#46-validation)).
- [ ] **Storage** ([storage](../storage/README.md)): `DataSection`, `Scope`, `PlayerData`, `Profile`, `Players`
  and the `sections` registry; the BSON transcoder; the in-memory and the MongoDB implementations;
  `players`, `profiles` and `members` with their indexes ([§4.3](../storage/README.md#43-indexes)).
- [ ] **Leases and sessions:** acquiring with `$$NOW`, renewing every 30 s, releasing, and releasing
  the leases of a previous run at start ([§5.1](../storage/README.md#51-the-lease)); joining in the
  configuration phase with the 10 s wait ([§5.2](../storage/README.md#52-joining)); autosaves spread by UUID,
  saves on leave, on stop and on `save()`, the account and the member in one transaction
  ([§5.4](../storage/README.md#54-saving)); presence (`online`) set and cleared with the lease.
- [ ] **Never losing data:** unknown sections kept; the version of each section stamped, and a section
  newer than the code kept unchanged and not saved ([§4.7](../storage/README.md#47-section-versions-and-migrations));
  the failures of [§6](../storage/README.md#6-failures), with `failed-saves/` and a `storage-replay` tool run
  from Gradle like `verifyWorld`; size warnings.
- [ ] **Profiles, the minimum:** a server declares its game (`profiles("alpha")`); the first join to a
  game creates a profile and selects it ([§4.6](../storage/README.md#46-profiles-creating-selecting-deleting)).
  The lobby and the sandbox load accounts only.
- [ ] **Messaging** ([messaging](../messaging/README.md)): `Channel` (a network-wide registry), `Target`,
  `publish` and `subscribe`; one change stream filtered for this server, resumed from its token
  ([§4.1](../messaging/README.md#41-transport)); local delivery ([§4.7](../messaging/README.md#47-local-delivery));
  the 16 KB and rate limits ([§4.10](../messaging/README.md#410-limits)); `Presence.of`.
- [ ] **The server list** ([servers](../servers/README.md)): the `servers` document and its heartbeat, the states
  `starting`, `ready` and `stopping`, `SERVER_ID`, `SERVER_ADDRESS` and `MAX_PLAYERS`
  ([§4.1](../servers/README.md#41-the-server-list)); stopping sends players to another instance and waits up to
  10 s before saving and closing ([§4.4](../servers/README.md#44-draining-and-stopping)).
- [ ] **The proxy plugin:** discovery by change stream and a read every 10 s, the initial server,
  kicks redirected to a lobby, the ping ([§4.2](../servers/README.md#42-the-proxy)); transfers asked through
  messaging: `Destination.game`, `server` and `withPlayer` ([§4.3](../servers/README.md#43-transfers)).
- [ ] **Running it locally:** a `runProxy` task (a Velocity jar of a pinned version, downloaded with its
  checksum, the plugin, a forwarding secret generated once in `run/`) and `runNetworkDev` starting the
  proxy too, with the servers using that secret even in development.
- [ ] **Console commands** until the command system exists: `send <player> <destination>` and
  `servers`, as `ConsoleCommand`s.

**Left for later:** publishing to `resources`, whose only reader is the web API
([registry §4.7](../registry/README.md#47-publishing-for-the-web-api), phase 7).

**Milestone:** with MongoDB and `runNetworkDev`, a player joins through the proxy and lands in the
lobby; `send <player> sandbox` in the lobby's console moves them, and the sandbox waits for the lobby's
save before loading them (a test section in the sandbox counts their joins across servers). After
`kill -9` of a server, the player can join again once its lease expires, or at once when the server
restarts with the same `SERVER_ID`.

### 5.2 Phase 2: Plumbing

**Goal:** what every visible feature uses: who may do what, commands, menus and the HUD.

- [ ] **Permissions** ([permissions](../permissions/README.md)): nodes with wildcards, negations and a
  game ([§4.1](../permissions/README.md#41-nodes)); ranks from the shared `content/ranks.json`
  ([§4.2](../permissions/README.md#42-ranks)); the `grants` collection
  ([§4.3](../permissions/README.md#43-grants)); effective permissions computed at join, changes
  through `permissions.changed`, expiries checked every minute
  ([§4.4](../permissions/README.md#44-effective-permissions)); the proxy's `PermissionProvider`
  ([§4.6](../permissions/README.md#46-the-proxy)).
- [ ] **Commands** ([commands](../commands/README.md)): the builder, the kinds of sender and their executors, the
  tree each sender sees, with permission nodes ([§4.1](../commands/README.md#41-a-command) to
  [§4.3](../commands/README.md#43-availability-the-tree-each-sender-sees)); typed arguments, offline players
  looked up off the tick thread ([§4.4](../commands/README.md#44-arguments)); the steps of
  [§4.5](../commands/README.md#45-running-a-command) (cooldowns, rate limit, `CommandEvent`, confirmations, the
  error reference); usage and help from the tree; validation at start; development commands.
- [ ] **The console moves onto commands:** `ServerCommands` and `ConsoleCommand` become commands with a
  console executor; `docs/api/CONSOLE.md` follows.
- [ ] **Menus** ([menus](../menus/README.md)): menus from layout strings, buttons, every click cancelled unless a
  handler acts, refreshes that send only the changed slots, pages
  ([§4.1](../menus/README.md#41-a-menu) to [§4.4](../menus/README.md#44-live-updates)); dialogs with one-time answers
  ([§4.5](../menus/README.md#45-dialogs)), then players' command confirmations use them; click spam
  ([§4.6](../menus/README.md#46-click-spam)); sounds ([§4.14](../menus/README.md#414-sounds-and-feedback)); the menu
  item in the last hotbar slot ([§4.9](../menus/README.md#49-the-menu-item), Q1).
- [ ] **HUD** ([HUD](../hud/README.md)): contributors, the action bar with flashes, the sidebar by priority
  sending only changed lines, the tab list ordered by rank weight with prefixes, boss bars, titles in a
  queue ([§4.1](../hud/README.md#41-contributors) to [§4.5](../hud/README.md#45-boss-bars-and-titles)).
- [ ] **Commands of phase 1's systems:** `/rank` and `/perm` ([permissions §4.7](../permissions/README.md#47-managing)),
  `/play`, `/lobby`, `/server`, `/send` ([servers §4.3](../servers/README.md#43-transfers)); the console
  commands of phase 1 go.
- [ ] **The lobby's game selector**, opened by the menu item.

**Stand-ins:**

* Command messages are translatable components with an English fallback and component arguments.
  Clients show the fallback until the pack has language files (phase 4); placeholders in messages
  come in phase 5 ([commands §4.6](../commands/README.md#46-messages)).
* `.audited()` command parts write a log line until moderation's `staff_actions` exists (phase 7).
* Menu buttons are plain item stacks until items exist (phase 3). No menu takes items yet, so input
  slots wait for the mailbox (phase 4).
* The HUD draws plain text until the pack has its fonts (phase 4).

**Milestone:** in the lobby, the hotbar item opens the game selector and a click sends the player to
alpha. `/rank grant <player> pyrocube:admin <reason>` run on another server changes their tab list prefix and
shows the new commands in their tab completion within a second. A command they may not use answers
exactly like one that does not exist.

### 5.3 Phase 3: Items and combat

**Goal:** holding, fighting with and using custom items, in areas with rules.

- [ ] **Regions** ([regions](../regions/README.md)): boxes and flags, overlaps, the chunk index, enter and leave
  events, the api, `content/regions/<world>.json` ([§4.1](../regions/README.md#41-a-region) to
  [§4.6](../regions/README.md#46-api)); a development command that prints the box of a selection (Q1).
- [ ] **Stats and combat** ([stats](../stats/README.md)): stats and their sources, the stat sheet,
  health, mana, the damage formula, the combat flow, kills and assists
  ([§4.1](../stats/README.md#41-stats) to [§4.7](../stats/README.md#47-kills-and-assists)); the
  display on the action bar ([§4.8](../stats/README.md#48-display)); combat state and regeneration
  ([§4.15](../stats/README.md#415-combat-state-and-regeneration)). PvP only where a region allows it.
- [ ] **Popups** ([holograms §4.10](../holograms/README.md#410-holograms-from-code)): holograms made from code,
  removed after a time. Damage indicators use them from the start (holograms Q4), so they are written
  once.
- [ ] **Capabilities, the item half** ([capabilities](../capabilities/README.md)): `Capability`, providers and
  lookups, `ItemAccess`, resource types ([§4.6](../capabilities/README.md#46-resource-types)), resource storage
  and tanks ([§4.8](../capabilities/README.md#48-tanks-the-storage-of-every-definition)), moving, display.
- [ ] **Custom items** ([items](../items/README.md)): `CustomItem`, `StandardItem` and data files
  ([§6.3](../items/README.md#63-data-files)); rarities and categories; the stats an item carries; lore
  from the same function as combat; creating and refreshing ([§14.2](../items/README.md#142-refreshing));
  stacking and uniqueness ([§15](../items/README.md#15-stacking-and-uniqueness)); stored resources
  ([§11](../items/README.md#11-stored-resources)); creative mode
  ([§19](../items/README.md#19-security)); menus draw their buttons from items. Abilities wait for
  mechanics, two steps down.
- [ ] **The inventory in storage:** the `pyrocube:inventory` section, the NBT container codec and the
  `index` field ([items §17](../items/README.md#17-persistence), [storage §4.5](../storage/README.md#45-encoding)).
- [ ] **`checkContent`** ([registry §4.15](../registry/README.md#415-checking-content-at-build-time)), with the
  first data files.
- [ ] **Mechanics** ([mechanics](../mechanics/README.md)): `Mechanic` with its parameter codec, the
  context, triggers, abilities and the pipeline ([§4.5](../mechanics/README.md#45-the-pipeline));
  cooldowns, long ones in a section ([§4.6](../mechanics/README.md#46-cooldowns)); costs in mana or
  in the source item's resources ([§4.7](../mechanics/README.md#47-costs)); events, feedback,
  targeting; the first mechanics ([§5](../mechanics/README.md#5-the-first-mechanics)).
- [ ] **Abilities on items** ([items §10](../items/README.md#10-abilities)): declared in item files,
  validated against the mechanics, found on the held item by the trigger listeners.

**Milestone:** in the sandbox, a sword written in a data file shows its stats in its lore and deals
the damage they say; its ability costs mana, shown on the action bar, and has a cooldown; damage
indicators pop up. A PvP region allows fighting another player, and the area around it does not. The
inventory comes back byte for byte after a relog and after moving to another server. A custom item
forged by a creative client is refused.

### 5.4 Phase 4: World content

**Goal:** something to mine and fight, machines that run, and how it all looks.

- [ ] **Resource pack** ([resource pack](../resource-pack/README.md)): `resource-pack/` sources, a reproducible build
  in `buildSrc` run by `buildNetwork`, item models from the content and the check against it, sending
  at configuration as a required pack ([§4.1](../resource-pack/README.md#41-sources) to
  [§4.6](../resource-pack/README.md#46-sending)); English language files
  ([§4.10](../resource-pack/README.md#410-translations), Q2); `devPack` and the development server serving it
  ([§4.13](../resource-pack/README.md#413-development-loop)).
- [ ] **The HUD's looks:** fonts ([pack §4.4](../resource-pack/README.md#44-fonts-for-the-hud)), icons and glyph bars
  ([HUD §4.6](../hud/README.md#46-icons), [§4.11](../hud/README.md#411-glyph-bars)).
- [ ] **Tags** ([registry §4.10](../registry/README.md#410-tags)), for loot conditions, recipe ingredients and
  spawn tables.
- [ ] **Loot tables** ([mobs §4.6](../mobs/README.md#46-loot-tables)), shared by blocks, mobs
  and fishing.
- [ ] **Custom blocks** ([blocks](../blocks/README.md)): placing from items, breaking decided by
  the server with mining speed and drops ([§4.1](../blocks/README.md#41-custom-blocks) to
  [§4.3](../blocks/README.md#43-breaking)); regenerating blocks
  ([§4.4](../blocks/README.md#44-regenerating-blocks)); the vanilla behaviours the games need
  ([§4.5](../blocks/README.md#45-vanilla-behaviours-the-games-need)); block looks
  ([§4.9](../blocks/README.md#49-custom-block-looks), [pack §4.8](../resource-pack/README.md#48-custom-block-states));
  limits.
- [ ] **Capabilities, the block half:** caches for blocks ([§4.4](../capabilities/README.md#44-caches-for-blocks))
  and item slots.
- [ ] **Machine recipes** ([recipes §4.4](../recipes/README.md#44-machine-recipes)): the `recipes`
  registry and matching by id and tag; the crafting grid waits for phase 5.
- [ ] **Machines and networks:** machines with offline progress, capped at 24 h (Q2)
  ([§4.6](../blocks/README.md#46-machines)); cables and pipes for any resource
  ([§4.7](../blocks/README.md#47-resource-networks)).
- [ ] **The mailbox** ([economy §4.7](../economy/README.md#47-mailbox)), pulled forward from the economy: items
  delivered to a player in the `mail` collection and claimed in their session's save. Then the input
  slots of menus ([menus §4.3](../menus/README.md#43-input-slots)), which give back to the mailbox what a full
  inventory cannot take, and the machines' menus.
- [ ] **Mobs** ([mobs](../mobs/README.md)): definitions as custom entities with stats, AI presets,
  spawn zones in regions, drops ([§4.1](../mobs/README.md#41-mobs-are-entities) to
  [§4.4](../mobs/README.md#44-spawning)), limits.

**Stand-ins:** in production the pack is found through `RESOURCE_PACK_URL` and `RESOURCE_PACK_SHA1`
until the web API serves it from GridFS ([pack §4.5](../resource-pack/README.md#45-hosting), phase 7).

**Milestone:** with the pack required, a custom ore in a mining region breaks at the speed of the
player's tool, drops from its loot table and comes back after its delay. A mob of a spawn zone fights
back and drops its loot. A generator feeds a machine through a cable, and the machine catches up on
what it missed while its chunk was unloaded. With a full inventory, closing the machine's menu sends
its input items to the mailbox.

### 5.5 Phase 5: Progression

**Goal:** reasons to keep playing: quests, skills, recipes to unlock, and the NPCs that hand them out.

- [ ] **Placeholders** ([placeholders](../placeholders/README.md)): syntax, templates and the registry, formats,
  subjects and context, translations and conditions, change signals, the first placeholders
  ([§4.1](../placeholders/README.md#41-syntax) to [§4.8](../placeholders/README.md#48-the-first-placeholders)). Command
  messages start using them.
- [ ] **Holograms** ([holograms](../holograms/README.md)): elements and their entities, holograms as content,
  layout, placeholders, per-player content, clicks, range and refresh
  ([§4.1](../holograms/README.md#41-elements-and-their-entities) to [§4.5](../holograms/README.md#45-per-player-content),
  [§4.7](../holograms/README.md#47-clicks), [§4.9](../holograms/README.md#49-range-viewers-and-refresh)). Clicks run the
  actions of data-driven menus, so that part of [menus §4.8](../menus/README.md#48-data-driven-menus) comes
  with them.
- [ ] **Quests** ([quests](../quests/README.md)): definitions, the general objective, condition
  and reward types ([§6](../quests/README.md#6-building-blocks)), progress
  ([§7](../quests/README.md#7-progress)), the engine
  ([§8.1](../quests/README.md#81-from-events-to-progress) to
  [§8.3](../quests/README.md#83-starting)), abandoning
  ([§8.11](../quests/README.md#811-abandoning-and-resetting)), advancements
  ([§9](../quests/README.md#9-advancements)), the log and the tracker
  ([§10](../quests/README.md#10-presentation)). Holograms get `visible_if`.
- [ ] **Skills and collections** ([skills](../skills/README.md)): skills, XP sources from blocks and
  mobs, levels, unlocks, collections, their data ([§4.1](../skills/README.md#41-skills) to
  [§4.6](../skills/README.md#46-saved-data)).
- [ ] **Crafting** ([recipes](../recipes/README.md)): the crafting grid
  ([§4.3](../recipes/README.md#43-the-crafting-grid)), the recipe book and viewer
  ([§4.6](../recipes/README.md#46-the-recipe-book-and-the-recipe-viewer)), recipes locked by
  unlocks.
- [ ] **NPCs** ([NPCs](../npcs/README.md)): definitions, entities with pasted skins (Q1), per-player
  visibility, interaction, dialogues built from quest conditions and rewards, names as holograms
  ([§4.1](../npcs/README.md#41-npc-definitions) to [§4.5](../npcs/README.md#45-placeholders),
  [§4.9](../npcs/README.md#49-holograms)). The talk and deliver objectives of quests come with
  them.

**Milestone:** an NPC with a hologram name offers a quest in a dialogue: mine ten ores and kill five
mobs. The tracker counts both; the reward gives an item and mining XP; the level reached unlocks a
recipe, which the crafting grid then accepts. The quest's advancement shows in the vanilla screen.

### 5.6 Phase 6: The alpha loop

**Goal:** owned worlds and trading: the loop of Project Alpha, on two instances of alpha.

- [ ] **Profiles, the rest** ([storage](../storage/README.md)): the profile menu to select, create, delete and
  restore ([§4.6](../storage/README.md#46-profiles-creating-selecting-deleting),
  [§4.9](../storage/README.md#49-profile-slots-and-recovery)); profile modes
  ([§4.8](../storage/README.md#48-profile-modes)); slots as numeric limits
  ([permissions §4.9](../permissions/README.md#49-numeric-limits)); shared profile data
  ([§5.7](../storage/README.md#57-shared-profile-data)); `saveTogether`
  ([§5.6](../storage/README.md#56-saving-several-players-at-once)); `peek`, cached in each process
  ([§5.8](../storage/README.md#58-reading-offline-players)).
- [ ] **Jobs** ([servers §4.6](../servers/README.md#46-background-jobs)) and **request and reply**
  ([messaging §4.4](../messaging/README.md#44-request-and-reply)).
- [ ] **Economy** ([economy](../economy/README.md)): currencies, purses, the bank on shared data, the ledger
  ([§4.1](../economy/README.md#41-currencies) to [§4.5](../economy/README.md#45-the-ledger), without external currencies);
  trades with their safety ([§4.6](../economy/README.md#46-trades), [§4.16](../economy/README.md#416-trade-safety)); money
  in the mailbox; NPC shops ([§4.8](../economy/README.md#48-npc-shops)); duplicate detection as a job
  ([§4.11](../economy/README.md#411-duplicate-detection)); profile mode restrictions
  ([§4.17](../economy/README.md#417-profile-mode-restrictions)); a game's setup
  ([§4.19](../economy/README.md#419-games-and-the-economy)); costs and payments
  ([§4.21](../economy/README.md#421-costs-and-payments)).
- [ ] **Social** ([social](../social/README.md)): chat channels, private messages, friends, parties, co-op
  invitations, privacy and ignoring ([§4.1](../social/README.md#41-chat) to
  [§4.5](../social/README.md#45-privacy-settings-and-ignoring)).
- [ ] **Islands** ([islands](../islands/README.md)): a PUMP world per profile in GridFS, hosted by one instance
  through a lease, created from a template, unloaded when empty, building and visitors through regions,
  deleting and restoring, roles ([§4.1](../islands/README.md#41-an-island-is-a-pump-world) to
  [§4.8](../islands/README.md#48-roles-and-permissions)); `Destination.island`
  ([servers §4.3](../servers/README.md#43-transfers)).
- [ ] **Alpha's choices**, recorded in the game's design before this phase: its currencies and the parts of the
  economy it opens (economy Q4), its profile and member limits (storage Q1), its modes, its island size
  (islands Q1).

**Stand-ins:** chat has no filter and no chat log until moderation (phase 7).

**Milestone:** on `alpha-1` and `alpha-2`, a new player gets a profile and an island from the template,
and builds a machine on it. They invite a co-op member who plays on the other instance; both use the
bank at once and both deposits count. They trade with a third player and buy from an NPC shop. When
everyone leaves, the island unloads, and the next visit loads it on whichever instance has room.

### 5.7 Phase 7: Before the public

**Goal:** what must exist before strangers play: moderation, the public API, and deploys and failures
that players do not notice.

- [ ] **Moderation** ([moderation](../moderation/README.md)): punishments and their ladders, enforced at the proxy;
  reports; staff tools; linked accounts and IPs; snapshots restored through the mailbox; the chat
  filter; the audit trail, which `.audited()` commands now write; privacy; staff tools across servers
  ([§4.1](../moderation/README.md#41-punishments) to [§4.10](../moderation/README.md#410-cross-server-staff-tools));
  staff mode ([permissions §4.11](../permissions/README.md#411-staff-mode)).
- [ ] **Web API** ([web API](../web-api/README.md)): the `web-api` module and process, conventions, the profile and
  resource endpoints, privacy, keys and rate limits, freshness and ETags, the OpenAPI description
  ([§4](../web-api/README.md#4-architecture) to [§10](../web-api/README.md#10-security)). It brings the publishing of the
  registries and the content changelog with it, its only reader
  ([registry §4.7](../registry/README.md#47-publishing-for-the-web-api),
  [§4.14](../registry/README.md#414-content-changelog)), and serves the pack from GridFS
  ([pack §4.5](../resource-pack/README.md#45-hosting)).
- [ ] **Data of players:** export and erasure ([storage §5.9](../storage/README.md#59-exporting-and-erasing-a-player)),
  backups and a first restore drill ([§5.10](../storage/README.md#510-backups-and-point-in-time-restore)).
- [ ] **Deploys:** draining ([servers §4.4](../servers/README.md#44-draining-and-stopping)); `/health` and
  `/metrics`, with the metrics of storage and messaging ([§4.13](../servers/README.md#413-health-and-metrics),
  [storage §5.11](../storage/README.md#511-metrics), [messaging §4.11](../messaging/README.md#411-observability));
  scheduled restarts with the HUD's countdown ([§4.10](../servers/README.md#410-scheduled-restarts),
  [HUD §4.10](../hud/README.md#410-countdowns)).
- [ ] **Failures players should not see:** limbo, a small module that starts without storage
  ([§4.9](../servers/README.md#49-limbo)); feature flags ([registry §4.12](../registry/README.md#412-feature-flags)) and
  maintenance mode on top of them ([servers §4.7](../servers/README.md#47-maintenance-mode)). With flags, shops,
  loot tables, recipes, quests, NPCs and spawn zones each add their `Flags.enabled` check.

**Milestone:** a deploy drains the old instances of alpha without kicking anyone. A ban made on alpha
disconnects the player at the proxy and refuses their next login. A snapshot restored by staff arrives
in the player's mailbox. The web API serves a player's profile and hides what their settings hide. If
every lobby restarts at once, players wait in limbo instead of being disconnected.

## 6. Questions to answer before each phase

The open questions of the designs that shape a phase's slice. Each has the design's default, which
holds if nobody decides.

| Phase | Question | Default |
|---|---|---|
| 1 | Hosting of MongoDB ([storage Q3](../storage/README.md#11-open-questions)) | a three-node replica set with daily backups; development uses the single-node one of storage §8 |
| 1 | The orchestrator ([servers Q1](../servers/README.md#7-open-questions)) | Docker Compose |
| 2 | The ranks and their perks ([permissions Q1](../permissions/README.md#7-open-questions)) | the example of §4.2 |
| 2 | Rate limit of commands, staff exempt? ([commands Q2](../commands/README.md#7-open-questions)) | 10 lines in 5 s, staff not exempt |
| 2 | A core set of staff commands like `/tp`, `/gamemode` ([commands Q3](../commands/README.md#7-open-questions)) | only `help`; the sandbox adds its own development commands |
| 3 | Text in data files: JSON text or MiniMessage ([items Q2](../items/README.md#30-open-questions)) | JSON text |
| 3 | How creative-mode staff are trusted ([items Q4](../items/README.md#30-open-questions)) | only with `pyrocube.creative.custom_items` |
| 3 | Cooldown and cost reductions as stats ([stats Q2](../stats/README.md#7-open-questions)) | yes, when the first item needs one |
| 4 | The offline progress cap of machines ([blocks Q2](../blocks/README.md#7-open-questions)) | 24 hours |
| 4 | Sides of machines chosen by players ([capabilities Q1](../capabilities/README.md#7-open-questions)) | no, the definition's `sides` |
| 5 | Active quests at once, daily reset ([quests Q2, Q3](../quests/README.md#15-open-questions)) | 10; 00:00 UTC |
| 5 | Alpha's skills ([skills Q2](../skills/README.md#7-open-questions)) | none: the game's design lists them before its content is written |
| 6 | Alpha's currencies and economy parts ([economy Q4](../economy/README.md#7-open-questions)) | none: a game opens nothing until the game's design says so |
| 6 | Profiles per player and members per profile ([storage Q1](../storage/README.md#11-open-questions)) | 5 and 5 |
| 6 | Market fees ([economy Q1](../economy/README.md#7-open-questions)) | 1 % to list, 1 % on sales |
| 7 | Punishment reasons and ladders ([moderation Q1](../moderation/README.md#7-open-questions)) | the examples of §4.1 |
| 7 | Public categories, limits per key ([web API Q1, Q3](../web-api/README.md#14-open-questions)) | all public, 120 requests a minute |

## 7. What waits, and what pulls it in

Everything the phases leave out. A part moves into the next phase that starts after what pulls it in
happens; until then nobody writes code for it.

### 7.1 Pulled by a game's content

What a game's design asks for when its content is written. Most of it is listed in
Project Alpha or Project Beta already.

| Part | Design | Likely first |
|---|---|---|
| Bazaar, price history | [economy §4.10](../economy/README.md#410-bazaar), [§4.15](../economy/README.md#415-price-history) | alpha, at launch |
| Auction house and its rules | [economy §4.9](../economy/README.md#49-auction-house), [§4.14](../economy/README.md#414-auction-rules) | alpha |
| Bank tiers and interest, daily rewards | [economy §4.13](../economy/README.md#413-bank-tiers-and-interest), [§4.18](../economy/README.md#418-daily-rewards) | alpha |
| Physical currencies | [economy §4.20](../economy/README.md#420-physical-currencies) | beta |
| Worker machines, item transport, machine upgrades, storage blocks, multiblocks | [blocks §4.11](../blocks/README.md#411-worker-machines) to [§4.15](../blocks/README.md#415-multiblock-structures) | alpha |
| Island upgrades, value, settings, public islands, visitor limits and log, warps | [islands §4.9](../islands/README.md#49-upgrades) to [§4.14](../islands/README.md#414-island-warps) | alpha |
| Modifiers | [items §9](../items/README.md#9-modifiers) | the first reforge or enchantment |
| Sets with passive and set abilities, accessories | [items §20](../items/README.md#20-sets), [§21](../items/README.md#21-accessories), [mechanics §4.8](../mechanics/README.md#48-passive-and-set-abilities) | either |
| Backpacks with storage pages, sacks, wardrobe, skins, consumables | [items §22](../items/README.md#22-backpacks-and-storage) to [§26](../items/README.md#26-consumables), [menus §4.12](../menus/README.md#412-storage-pages) | either |
| Upgrade recipes, forge, salvaging, quick crafting, combining, brewing, discovery | [recipes §4.5](../recipes/README.md#45-upgrade-recipes), [§4.7](../recipes/README.md#47-the-forge) to [§4.12](../recipes/README.md#412-recipe-discovery) | alpha |
| Bestiary, profile level, level caps, perk trees | [skills §4.8](../skills/README.md#48-perk-trees), [§4.10](../skills/README.md#410-bestiary) to [§4.12](../skills/README.md#412-level-caps) | alpha |
| Leaderboards, weekly ones, with paginated hologram boards | [skills §4.7](../skills/README.md#47-leaderboards), [§4.13](../skills/README.md#413-weekly-leaderboards), [holograms §4.6](../holograms/README.md#46-lists-and-pages) | either |
| Runs, for dungeons and raids | [servers §4.11](../servers/README.md#411-runs) | beta |
| Bosses, elite mobs, hunts, party scaling, world events | [mobs §4.5](../mobs/README.md#45-bosses), [§4.9](../mobs/README.md#49-elite-mobs) to [§4.12](../mobs/README.md#412-world-events) | beta |
| Persistent creatures, pets, custom models | [mobs §4.7](../mobs/README.md#47-persistent-creatures), [§4.13](../mobs/README.md#413-pets), [§4.14](../mobs/README.md#414-custom-models) | either |
| Chains and branches, shared quests, bounty boards, repeating quests, time limits, waypoints | [quests §8.4](../quests/README.md#84-repeating-quests) to [§8.9](../quests/README.md#89-bounty-boards), [§8.12](../quests/README.md#812-tracking-and-waypoints), [HUD §4.8](../hud/README.md#48-objective-compass) | beta |
| Travelling merchants, patrols, reputation, cutscenes | [NPCs §4.6](../npcs/README.md#46-travelling-merchants) to [§4.8](../npcs/README.md#48-reputation), [§4.10](../npcs/README.md#410-cutscenes) | beta |
| Environment, discovery and warps, effects, temporary regions, death rules | [regions §4.8](../regions/README.md#48-environment) to [§4.12](../regions/README.md#412-death-rules) | beta |
| Elements and resistances, shields and healing, on-hit stats, persistent buffs | [stats §4.11](../stats/README.md#411-elements-and-resistances) to [§4.14](../stats/README.md#414-persistent-buffs) | beta |
| Sequences, charged and toggled abilities, status effects, visuals | [mechanics §4.13](../mechanics/README.md#413-sequences) to [§4.16](../mechanics/README.md#416-visuals) | beta |
| Guilds, party finder | [social §4.6](../social/README.md#46-guilds), [§4.10](../social/README.md#410-party-finder) | beta |
| Abilities against players, PvP balance, the combat log | [mechanics §4.17](../mechanics/README.md#417-abilities-against-players), [stats §4.16](../stats/README.md#416-pvp-balance), [§4.17](../stats/README.md#417-combat-log) | a game with PvP (none yet, stats Q1) |
| Custom armour | [pack §4.7](../resource-pack/README.md#47-custom-armour) | the first armour set |

Not designed yet, and so in no phase: the classes and the dungeon content of beta, the rituals of
alpha, a large storage network for islands, client-side anti-cheat
([the index](../README.md#writing-a-design)).

### 7.2 Pulled by writing content

| Part | Design | When |
|---|---|---|
| Reloading content in development | [registry §4.16](../registry/README.md#416-reloading-in-development) | restarting to see a change slows content work down |
| Editors for regions, NPCs and holograms | [regions §4.7](../regions/README.md#47-region-editor), [NPCs §4.11](../npcs/README.md#411-npc-editor), [holograms §4.12](../holograms/README.md#412-editor) | the same |
| Aliases | [registry §4.11](../registry/README.md#411-aliases) | the first id that must be renamed |
| Section upgraders | [storage §4.7](../storage/README.md#47-section-versions-and-migrations) | the first section whose layout changes incompatibly (version stamps are in phase 1) |
| Commands as data, the rest of data-driven menus | [commands §4.9](../commands/README.md#49-commands-as-data), [menus §4.8](../menus/README.md#48-data-driven-menus) | a game writes its menus in files |
| Searching and sorting menus, shared views, custom backgrounds | [menus §4.10](../menus/README.md#410-searching-sorting-and-filtering), [§4.11](../menus/README.md#411-shared-views), [§4.13](../menus/README.md#413-custom-backgrounds), [pack §4.9](../resource-pack/README.md#49-menu-textures) | the auction house, co-op storages, a menu with its own texture |
| Name tags, toasts, player settings of the HUD | [HUD §4.7](../hud/README.md#47-name-tags), [§4.9](../hud/README.md#49-toasts), [§4.12](../hud/README.md#412-player-settings) | ranks over heads; the first toast; the first setting |
| Announcements, network events | [messaging §4.8](../messaging/README.md#48-announcements), [§4.9](../messaging/README.md#49-network-events) | the first tip, the first legendary drop |
| Seasonal quests, XP boosts | [quests §8.10](../quests/README.md#810-seasonal-quests), [skills §4.9](../skills/README.md#49-xp-boosts) | the first event (they need feature flags, phase 7) |
| Tracks, perks and cosmetics of ranks, diagnosing | [permissions §4.8](../permissions/README.md#48-tracks), [§4.10](../permissions/README.md#410-rank-perks-and-cosmetics), [§4.12](../permissions/README.md#412-diagnosing) | a staff ladder; the store |
| Items in chat, mentions and emotes, offline messages, best friends | [social §4.7](../social/README.md#47-showing-items-in-chat) to [§4.9](../social/README.md#49-offline-messages), [§4.11](../social/README.md#411-best-friends) | players ask for them |
| Origin and history of items | [items §27](../items/README.md#27-origin-and-history) | the first duplicate to investigate |
| Version overlays | [pack §4.11](../resource-pack/README.md#411-version-overlays) | a second client version |
| The other endpoints of the web API | [web API §6](../web-api/README.md#6-endpoints) (auctions, bazaar, leaderboards, guilds, online status) | their system exists (web API Q4) |

### 7.3 Pulled by a measurement

Built only if the numbers of `/metrics` ask for them; the network is correct without them.

| Part | Design | When |
|---|---|---|
| The cache in Valkey | [storage §5.12](../storage/README.md#512-cache-in-valkey) | joins or peeks are slow, or MongoDB is loaded by reads |
| Skipping unchanged sections when saving | [storage §5.4](../storage/README.md#54-saving) | saves are a visible share of the database's writes |
| Messaging over Valkey | [messaging Q1](../messaging/README.md#7-open-questions) | the 95th percentile of latency passes 200 ms |
| Hover on holograms | [holograms §4.8](../holograms/README.md#48-hover) | measured in a busy hub first (holograms Q3) |
| Queues | [servers §4.8](../servers/README.md#48-queues) | a game fills its instances |
| Scaling hints | [servers §4.12](../servers/README.md#412-scaling-hints) | the orchestrator starts instances by itself |
| An economy health report | [economy §4.12](../economy/README.md#412-economy-health) | the economy is live and staff watch it |

### 7.4 Pulled by running in public

| Part | Design |
|---|---|
| Anti-cheat signals, evidence, name and skin screening, automatic punishments, appeals, alerts outside the game, staff statistics | [moderation §4.11](../moderation/README.md#411-anti-cheat-signals) to [§4.17](../moderation/README.md#417-staff-statistics) |
| External currencies | [economy §4.4](../economy/README.md#44-external-currencies) (not at launch, economy Q3) |

## 8. Changes to the code that exists

**`PyroServer.start()`** gains the steps of the systems, each added by the phase that builds it:

```
start()
  ├─ read the environment: + SERVER_ID, MONGO_URI, PYRO_DEV                  phase 1
  ├─ MinecraftServer.init
  ├─ storage, messaging, the server list (state: starting)                   phase 1
  ├─ the join listener of storage; grants at join                            phases 1, 2
  ├─ built-in commands                                                       phase 2: through the command system
  ├─ onInitialize()          content registered first, then worlds opened
  ├─ freeze and validate the registries                                      phase 1
  ├─ listeners of systems: Items.listen, ability triggers, ...               phase 3
  ├─ publish the registries in the background                                phase 7
  ├─ server.start (state: ready)
  └─ console, onPostInitialize

stop()
  ├─ state: stopping; players sent to another instance, up to 10 s           phase 1
  ├─ onStop
  ├─ sessions saved (failed-saves/ as the last resort)                        phase 1
  ├─ worlds closed (as today); islands uploaded                             phase 6
  └─ the server's document removed                                           phase 1
```

**Elsewhere:**

* `ServerCommands` and `ConsoleCommand` move onto the command system (phase 2).
* `proxy-plugin`: no `core:api`, the MongoDB driver bundled (phase 1).
* `buildSrc`: `runProxy` and the proxy in `runNetworkDev` (phase 1), the pack tasks (phase 4),
  `checkContent` (phase 3), `mongoTest` (phase 1).
* New modules: `web-api` and `limbo` (phase 7).
* `docs/ARCHITECTURE.md`: "nothing in the code talks between servers yet" stops being true in phase 1;
  each new seam gets its row.

## 9. Risks to retire early

Things the designs assume and the first phases should prove, before much is built on them:

| Risk | Proven by | Phase |
|---|---|---|
| Minestom codecs written to BSON and back lose nothing; item stacks in NBT come back equal | the round-trip tests of storage, first with sections, then with stacks with byte, short and array components | 1, 3 |
| The lease orders a server switch: the target waits for the source's save, and the wait stays short | the milestone of phase 1 under a script that switches a player in a loop | 1 |
| Change streams on a single-node replica set are fast enough, and resume after a disconnection | messaging's tests, latency logged | 1 |
| The combat flow and indicators hold their tick time with many mobs | `status` in the console until `/metrics` exists | 3, 4 |
| Machines and resource networks catch up offline without long ticks | a test island full of machines, loaded after a day | 4 |
| An island moves between instances without loss: uploaded on unload, downloaded once | the milestone of phase 6, with an instance killed during an upload | 6 |
