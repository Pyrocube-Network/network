# Custom blocks and machines

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md) (`blocks`), the
[worlds api and PUMP](../../pump/CUSTOM_CONTENT.md) (block handlers and NBT),
[Custom items](../items/README.md) (placing items), [Capabilities](../capabilities/README.md)
(resource storage, item slots), [Stats](../stats/README.md) (mining speed, fortune),
[Regions](../regions/README.md), [Menus](../menus/README.md), [Recipes](../recipes/README.md)
(machine recipes), [Mobs §4.6](../mobs/README.md#46-loot-tables) (drops). **Code:** `core:api`,
package `net.pyrocube.core.api.block` (not written yet).

## 1. Purpose

Minestom has no vanilla block behaviour: breaking takes whatever time the client decides, no drops,
no crop growth, no fluids flowing, no furnaces. Games need blocks to break at a speed set by stats
and tools, drop loot and regenerate in mines, and many want **machines**: blocks that process items
over time and use **resources** (energy, fluids, whatever a game defines), connected by **cables**
and **pipes**. Which blocks, machines and resources exist is content of each game; this design gives
the mechanisms. This design defines custom blocks, breaking, placing, the vanilla behaviours the
games need, machines with offline progress, and the networks that move resources and items.

## 2. Requirements

| # | Requirement |
|---|---|
| B1 | Breaking time is decided by the server from the block, the tool and the player's stats; the client cannot break faster. |
| B2 | Drops come from loot tables and count for skills and collections. |
| B3 | Machines keep their state with the chunk (PUMP), and catch up on the time their chunk was unloaded. |
| B4 | Machine and network tick costs are bounded per chunk and per island. |
| B5 | Resources and items move through the capabilities shared with items and entities ([Capabilities](../capabilities/README.md)): one network for every resource. |
| B6 | Removing a machine's code keeps its data (PUMP placeholder handler). |

## 3. Non-goals

* **Redstone.** Not planned.
* **Vanilla fluids flowing.** Islands that need water or lava behaviour get it as a specific block
  mechanic (a generator, §4.5).

## 4. Design

### 4.1 Custom blocks

```json
{
  "id": "pyrocube:smelter",
  "block": "minecraft:blast_furnace",
  "strength": 300,
  "breaking_power": 2,
  "drops": "pyrocube:blocks/smelter",
  "item": "pyrocube:smelter",
  "storage": { "energy": { "accepts": "pyrocube:energy", "capacity": 20000, "max_input": 200, "role": "input" } },
  "machine": { "recipes": "pyrocube:smelting", "slots": { "input": 1, "output": 4 }, "tick": 20 }
}
```

* An entry of the `blocks` registry ([registry §4.3](../registry/README.md#43-the-registries-of-the-network)),
  whose id is the key of its `BlockHandler`, so PUMP stores and restores it with the chunk.
* `block` is the state the client sees. `strength` and `breaking_power` decide breaking (§4.3).
* `item` is the item that places it and that it drops by default (the same id in both registries).
* `storage` gives the block its tanks and the `RESOURCES` capability ([capabilities §4.8](../capabilities/README.md#48-tanks-the-storage-of-every-definition)); a
  machine's `slots` give it the `ITEMS` capability
  ([capabilities §4.10](../capabilities/README.md#410-itemslots-the-second-standard-capability)).
* Vanilla blocks get breaking and drops from `content/block_properties.json` (strength, power, drop
  table, skill XP) without being custom blocks.

### 4.2 Placing

An item with a `places` field (the block id) places the block: on `PlayerBlockPlaceEvent` the placed
state is replaced by the custom block with its handler and initial NBT (with the owner profile and a
`placed_by_player` flag for skills). The region's `build` flag is checked first.

### 4.3 Breaking

Breaking is done by the server (B1):

* Every player has the `BLOCK_BREAK_SPEED` attribute at 0, so the client never finishes a block on its
  own and shows no progress by itself.
* `PlayerStartDiggingEvent` starts a dig: the server computes the time
  `ticks = strength × 30 ÷ max(mining_speed, 1)` (with the tool's `breaking_power` at least the
  block's, or the block cannot be broken), and sends the break animation stages
  (`BlockBreakAnimationPacket`) to nearby players as time passes.
* `PlayerCancelDiggingEvent`, a change of held item or looking away cancels it.
* When the time is reached: the region's `break` flag is checked, the block is removed (or replaced by
  bedrock while it regenerates, §4.4), its drops are rolled from its loot table with fortune
  (`mining_fortune` adds a chance of extra drops), given to the player, and counted for skills and
  collections ([skills §4.2](../skills/README.md#42-xp-sources)).
* **Drops go to the player's inventory**, or the ground at the block for the breaker only, if full.

### 4.4 Regenerating blocks

In regions with `regenerate_blocks` (mines, forests of a hub), a broken block becomes a placeholder
(bedrock, or a configured block) and comes back after a delay from the block's properties. Pending
regenerations are kept in memory and rebuilt at start from the region's content (a hub's mines come
back whole after a restart).

### 4.5 Vanilla behaviours the games need

Implemented as block handlers or small tick systems, only where a game asks for them:

| Behaviour | How |
|---|---|
| crops growing | a random tick on crop blocks of loaded chunks, with growth stages; farming fortune at harvest |
| saplings and trees | island-only: a sapling grows a tree from a template after a time |
| cobblestone generator | a custom block that produces cobblestone or ores on a timer, instead of fluid physics |
| doors, trapdoors, buttons | Minestom handlers that toggle state |

### 4.6 Machines

A machine is a custom block with a tickable `BlockHandler`:

* **State lives in the block's NBT** (PUMP's rule, [CUSTOM_CONTENT.md](../../pump/CUSTOM_CONTENT.md#rules-for-machines)):
  progress, its tanks (`storage`), owner profile, `last_tick` (wall-clock time), and its slots as NBT item
  containers. The handler writes its state back with `instance.setBlock(pos, block.withNbt(...))` when
  it changes.
* **Ticks** every `tick` ticks (20 by default), staggered by position so machines of one chunk do not
  all run in the same tick.
* **Processing:** a machine recipe ([recipes §4.4](../recipes/README.md#44-machine-recipes)) takes
  items from input slots and resources (energy, a fluid) from its tanks, takes time, and produces
  items into output slots and resources into its tanks.
* **Menu:** right click opens a menu with its slots, tanks and progress
  ([menus §4.3](../menus/README.md#43-input-slots)); the region's `interact` flag decides who may.
* **Offline progress (B3):** when a chunk loads, each machine computes the time since `last_tick`
  (capped at 24 hours), and runs that many operations at once, limited by its inputs (items and
  resources) and output space. Islands are unloaded when nobody is there, so this is how machines "work while you
  are away".
* **Breaking a machine** gives its item with the machine's state in the item's `custom_data`
  (its tanks, upgrade level), and its slot contents to the breaker (or their mailbox). Placing the item
  again restores it.
* **Removed code (B6):** an unregistered machine becomes PUMP's placeholder handler, with its NBT
  kept unchanged; it works again when its code is back.

### 4.7 Resource networks

* **Cables** are custom blocks that carry resources. A cable's definition says what it carries and
  how much per second: `"cable": { "carries": "pyrocube:energy", "rate": 1000 }`, or a tag
  (`"#pyrocube:fluids"`) for a pipe that carries any fluid. A game adds one cable per resource it
  wants moved (energy cables, fluid pipes, mana conduits); the network code is the same for all (B5).
* A **network** is the set of connected cables of one kind, plus the blocks touching them that expose
  `Capabilities.RESOURCES` on the touching side ([capabilities §4.7](../capabilities/README.md#47-resourcestorage-the-standard-capability)). Each of those is held in a
  `BlockCapabilityCache`, whose invalidation rebuilds the network locally
  ([capabilities §4.4](../capabilities/README.md#44-caches-for-blocks)).
* Networks are built when their chunks load and rebuilt locally when a cable, or a block next to
  one, is placed or broken (a search from the changed block, limited to loaded chunks and to 4096
  blocks).
* Every 20 ticks a network moves, for each type it carries, from the storages whose role is `output`
  (generators, a melter's metal) to those whose role is `input` (machines), by priority, up to its
  rate; `buffer` storages (batteries, tank blocks) take what the inputs left and give what they still
  miss. A cable carrying a tag moves each type found in an output to the inputs that accept it, and
  the rate is shared. Every move is the capabilities' `move`, so nothing is created or lost, and a
  machine charges an item in its slot the same way.
* A network that crosses an unloaded chunk is split there; nothing ticks in unloaded chunks.

### 4.8 Limits

* At most 64 machines per chunk and 512 per island (configurable), checked when placing (B4).
* Each server measures the time spent ticking machines and networks per island; an island over its
  budget is slowed (ticks less often) and staff are told.

### 4.9 Custom block looks

`block` names a vanilla state the client draws. To show **new** blocks (a smelter with its own
texture, a mithril ore), the pack redefines block states the game never uses:

* **Note block states:** 800 combinations of instrument, note and powered. The network never uses note
  blocks as note blocks, so every state can be a custom model. **Mushroom stem and block faces** give
  more.
* A block definition says `"look": { "model": "alpha:block/smelter" }` instead of a vanilla state (a
  model of the game's namespace, [resource pack §4.1](../resource-pack/README.md#41-sources); alpha's here).
  At build time, an allocator gives each such block a free state, and writes the mapping to
  `resource-pack/block_states.lock` in the repository, so a block keeps its state forever and saved
  worlds stay right ([resource pack §4.8](../resource-pack/README.md#48-custom-block-states)).
* The server places the allocated state. Players placing a vanilla note block get a block whose
  state is always the default (custom states are only placed by the server), and note blocks never
  update their state on neighbour changes (a block handler cancels it).
* Shapes that are not full blocks (a pedestal, a small crystal) are an `ItemDisplay` with a custom
  model on a barrier block, created when the chunk loads, removed with it, and never saved.

### 4.10 Block hooks

Every custom block's handler can implement any of these, through `CustomBlock`:

| Hook | When |
|---|---|
| `onPlace(ctx)` | placed by a player or a system; can refuse |
| `onBreak(ctx)` | broken; decides the drops (defaults to the loot table) |
| `onInteract(ctx)` | right click; returns whether it consumed the click |
| `onTick(ctx)` | machines (§4.6) |
| `onNeighbourChange(ctx)` | a block next to it changed: cables and multiblocks (§4.15) |
| `onLoad(ctx)`, `onUnload(ctx)` | the chunk loads or unloads: catch up, create and remove displays |

Hooks run on the instance's tick thread, receive the block's NBT and position, and write state with
`ctx.setNbt(...)`.

### 4.11 Worker machines

A **worker** is a machine that does a player's work on its own in a small area: it places and mines a
block, farms a crop, or fights the mobs it spawns. A game shows it as it likes (a small helper, a
golem, a drone) and decides which exist; this design gives the mechanism.

* A worker is a machine (§4.6) whose block is invisible (barrier), with a **mannequin entity** or a
  model for its look, created when the chunk loads, never saved: it is drawn from the block's NBT.
* Every `interval` seconds (shorter at higher tiers) it does one action on a free spot of its area
  (a square around it, 5×5 blocks by default): place a block or harvest it, and puts the drops in its internal
  storage (slots by tier). With full storage it stops.
* **Offline progress** uses the machine catch-up: `elapsed ÷ interval` actions, computed without
  placing blocks one by one (the area's state at load is drawn as "half done").
* **Fuel** items speed it up for a time; **upgrades** (a compactor, an auto-seller) are slots
  (§4.13).
* Workers count for collections when their storage is **collected** by the owner, not when they
  produce, so collections stay something the player does.
* A world can limit how many workers its owner places: islands read the `workers` upgrade
  ([islands §4.9](../islands/README.md#49-upgrades)); placing more is refused.
* Breaking a worker gives the worker item with its tier and returns its storage.

### 4.12 Item transport

Items move between machines and storage through **pipes**, built like resource networks (§4.7), with
the `ITEMS` capability ([capabilities §4.10](../capabilities/README.md#410-itemslots-the-second-standard-capability))
instead of `RESOURCES`:

* A pipe network connects inventories (machines' slots, storage blocks, chests). **Extraction**
  pipes pull from the block they face, **insertion** is into any other connected inventory.
* Every 20 ticks, each extraction point moves up to its tier's rate (1, 4, 16 stacks per second),
  to destinations chosen round-robin, filtered by **filters** on the pipe (an item list or a tag)
  and priorities.
* Moved items keep their data exactly (unique items move as themselves), and movements of unique
  items between inventories of the same island are not ledger lines: they stay within one owner.
* Networks cross only loaded chunks, like resource networks. Limits per island (§4.8) count pipes.

### 4.13 Machine upgrades

Machines have **upgrade slots** for items of category `upgrade`:

| Upgrade | Effect |
|---|---|
| speed | operations take less time, consume more resources |
| efficiency | fewer resources consumed per operation |
| capacity | more storage slots or tank capacity |
| fortune | a chance of extra output (ores, crops) |
| auto-sell | outputs are sold to the NPC price into the owner's mail, in batches |

Upgrades are read from the slots when they change and cached in the machine's state; the stacking of
several of the same upgrade has diminishing returns.

### 4.14 Storage blocks

* Custom chests with more room: pages of 54 slots (up to 3), opened as storage pages
  ([menus §4.12](../menus/README.md#412-storage-pages)).
* Contents are in the block's NBT, so they move with the island. A cap on pages keeps chunks small;
  a larger storage network is a later design.
* **Locks:** the placer can lock a storage block to the profile's members; the region's `interact`
  flag still applies.
* Breaking a full storage block keeps its contents in the dropped item (like machines), so nothing
  spills.

### 4.15 Multiblock structures

Some machines are built from several blocks: a 3×3×3 blast furnace with a controller in the middle of
one face.

* A **pattern** in the controller's definition lists the block (or tag) required at each offset, in any
  of the 4 horizontal rotations.
* The pattern is checked when the controller is placed and when a block of its area changes
  (`onNeighbourChange` of the parts, which point to their controller). A complete pattern **forms**
  the structure: the controller stores `formed: true` and its rotation.
* A formed structure unlocks bigger recipes or rates; breaking any part unforms it, and the
  controller stops.
* Parts are ordinary custom blocks marked as parts, so breaking and drops work as usual.
* **Hatches:** a part can expose the controller's capabilities (its tanks, its slots) on its own
  faces, through a provider that asks the controller, so a cable or a pipe can connect to the
  structure anywhere. Forming and unforming call `Capabilities.invalidate` for every hatch
  ([capabilities §4.4](../capabilities/README.md#44-caches-for-blocks)).

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `CustomBlock`, placing, breaking, regeneration, machines, networks | `core:api` | `net.pyrocube.core.api.block` |
| Blocks, block properties, machines of a game | the game's module | `content/blocks/`, `content/block_properties.json` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Mining fatigue to slow the client** | The old trick, with visible particles and odd animations; the `BLOCK_BREAK_SPEED` attribute does it cleanly. |
| **Client-decided breaking** | Fast-break cheats, and no way to use stats (B1). |
| **Machines ticking only while loaded** | Islands unload when empty, so machines would do nothing most of the time. Catching up on load gives the same result for a fraction of the cost. |
| **Machine state in a separate database** | It belongs with the block; PUMP already stores it atomically with the chunk. |
| **Vanilla fluid physics** | Costly to implement fully, and the games so far need only generators (§4.5). A game that needs flowing fluids adds them as a part of this system. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Vanilla hoppers | not supported; item pipes (§4.12) replace them |
| Q2 | The offline progress cap | 24 hours |

## 8. Testing plan

* A block breaks after exactly the computed time, never sooner whatever the client sends; a tool with
  too little breaking power cannot break it.
* Drops follow the loot table and fortune, count for skills and collections, and not for
  player-placed blocks.
* A machine saved, unloaded for one hour and loaded again has done one hour of work, limited by its
  inputs and output space.
* Breaking and placing a machine keeps its tanks and level.
* An energy cable moves energy from a generator to a machine, and a fluid pipe moves water from a
  pump to a tank, with the same network code; breaking the cable between them stops it.
* An unregistered machine handler keeps its NBT through a save.
