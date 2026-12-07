# Regions

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md). **Used by:**
[stats and combat](../stats/README.md) (PvP), [mechanics](../mechanics/README.md) (abilities that
are not allowed somewhere), [islands](../islands/README.md) (who may build),
[mobs](../mobs/README.md) (spawn zones), [quests](../quests/README.md) (areas to reach),
[HUD](../hud/README.md) (the location line), [blocks](../blocks/README.md) (mining areas). **Code:**
`core:api`, package `net.pyrocube.core.api.region` (not written yet).

## 1. Purpose

Many rules depend on *where* a player is: no PvP in the village, no building in the hub, no
teleport abilities in a boss arena, mobs spawn in the spider caves, blocks regenerate in the mines,
the sidebar shows "Spider Caves", a quest asks to reach the old tower. A **region** is a named area of
a world with **flags** (rules) and events when players enter and leave it. Every system asks regions
instead of keeping its own list of coordinates.

## 2. Requirements

| # | Requirement |
|---|---|
| G1 | Regions are data, per world, written by designers. |
| G2 | Asking "what applies here" is fast: it happens on every block placed, every hit, every ability. |
| G3 | Overlapping regions resolve predictably: a small arena inside a large village. |
| G4 | Entering and leaving are events, raised only when a player actually crosses a border. |
| G5 | A rule can depend on who the player is (island members may build, visitors may not). |
| G6 | Staff can bypass rules with a permission. |

## 3. Non-goals

* **Protection plugins' full feature set** (per-player claims, rent, selling plots). Islands are the
  only player-owned areas, and they are whole worlds ([islands](../islands/README.md)).
* **Arbitrary shapes.** Unions of boxes cover the maps the games need.
* **Regions that move.**

## 4. Design

### 4.1 A region

```json
{
  "id": "pyrocube:spider_caves",
  "world": "hub",
  "name": {"text": "Spider Caves", "color": "dark_purple"},
  "boxes": [ { "min": [-120, 20, 40], "max": [-60, 70, 110] },
             { "min": [-60, 20, 60],  "max": [-40, 50, 80] } ],
  "priority": 10,
  "flags": { "pvp": "deny", "build": "deny", "mob_spawning": "allow" }
}
```

* Regions are loaded from `content/regions/<world>.json` of the game's module, into the `regions`
  registry, and checked at start like all content.
* `world` names a world of the game (`hub`, `mines`) or the word `island` for regions every island
  gets ([islands §4.6](../islands/README.md#46-building-and-visitors)).
* A region is a union of boxes (inclusive block coordinates).
* Every world also has an implicit **world region** with priority 0, whose flags are the world's
  defaults.

### 4.2 Flags

| Flag | Values | Asked by |
|---|---|---|
| `pvp` | allow, deny | combat |
| `build`, `break`, `interact` | allow, deny, members | block placing, breaking, using blocks (doors, chests, machines) |
| `mob_spawning` | allow, deny | mobs spawning outside spawn zones |
| `movement_abilities` | allow, deny | mechanics tagged as movement (teleports, dashes) |
| `fall_damage`, `hunger`... | allow, deny | combat and the systems that apply them |
| `entry` | allow, deny, members | entering at all (pushed back at the border) |
| `regenerate_blocks` | allow, deny | mining areas where broken blocks come back ([blocks §4.3](../blocks/README.md#43-breaking)) |

* `members` asks the region's **owner**: a `RegionOwner` given by the system that owns the world
  (islands answer "is this player a member or a trusted visitor of this island?") (G5). Regions of
  worlds without an owner treat `members` as deny.
* Systems add their own flags by registering them (`Flags.REGISTRY`, with their values' codec), and
  data files can then use them.

### 4.3 Resolving overlaps

For a position and a flag (G3):

1. take the regions containing the position;
2. among those that set the flag, the one with the highest priority wins;
3. equal priorities: `deny` wins over `members`, which wins over `allow`;
4. no region sets it: the world region's value.

The name shown on the HUD is that of the highest-priority region with a name.

### 4.4 Fast lookups

* When a world opens, its regions are indexed by chunk: each chunk gets the list of regions whose
  boxes touch it. A lookup checks only the few regions of one chunk (G2).
* Each player has a cached **current set** of regions, updated by `PlayerMoveEvent` only when their
  block position changes. Flag checks for a player's own position read the cached set.

### 4.5 Enter and leave

* When a player's current set changes, `RegionEnterEvent` and `RegionLeaveEvent` fire for each region
  gained or lost (G4).
* `RegionEnterEvent` is cancellable: if cancelled (or `entry` denies it), the player is put back at
  their last position outside, with a message.
* Teleports into a region with `entry: deny` are refused before they happen.
* Quests have an objective type `pyrocube:enter_region {region}`, based on this event, better than
  coordinates and radii ([quests §6.1](../quests/README.md#61-objective-types)).

### 4.6 Api

```java
Regions.at(instance, point)                    // the regions at a position, by priority
Regions.allows(player, Flags.BUILD, point)     // the resolved flag, owner and bypass included
Regions.current(player)                        // the cached set of the player
```

* `allows` checks the `pyrocube.region.bypass` permission first (G6), so staff can fix things
  anywhere.
* Lookups are safe from any thread; region data is immutable after loading.

### 4.7 Region editor

Writing boxes by hand is slow. In development (`PYRO_DEV=true`):

* `/region wand` gives a tool: left and right click set the corners of a box, shown with particles
  along its edges.
* `/region create <id>`, `/region addbox <id>`, `/region flag <id> <flag> <value>`,
  `/region priority <id> <n>` change regions in memory and **write the content file** of the game's
  module (`content/regions/<world>.json`), formatted, so the change is reviewed and committed like any
  content.
* `/region show` draws the boxes of nearby regions; `/region here` lists the regions at the player's
  position with the resolved value of each flag, which explains surprises.
* Production servers refuse editing commands; `/region here` stays available to staff.

### 4.8 Environment

Regions can set how the area feels, applied when a player enters and undone when they leave:

| Field | Effect |
|---|---|
| `time` | a fixed time of day for the player (sent per player, the world's time does not change) |
| `weather` | clear, rain, thunder, per player |
| `music`, `ambience` | a sound from the pack, looped while inside ([resource pack](../resource-pack/README.md)) |
| `title` | a title on entry ("Spider Caves", with a subtitle and a level range), once per 5 minutes per region |
| `sidebar_name` | the location line of the sidebar ([HUD §4.3](../hud/README.md#43-sidebar)) |

The highest priority region with a field set decides it, like flags (§4.3).

### 4.9 Discovery and warps

* Entering a region with `"discoverable": true` for the first time marks it **discovered** in the
  member section `pyrocube:discovered`, with a toast ([HUD §4.9](../hud/README.md#49-toasts)).
  Quests and skills can count discoveries.
* A region can define a **warp**: a position and a name. Discovering the region unlocks the warp
  (`pyrocube:warp/<region>`, [skills §4.4](../skills/README.md#44-unlocks)); the warp menu and `/warp`
  list unlocked warps. Warps can also require other unlocks or a cost.
* Warping is refused in combat ([stats §4.15](../stats/README.md#415-combat-state-and-regeneration)) and
  to regions whose `entry` the player fails.

### 4.10 Region effects

A region can apply a **stat source** or a **status effect** to everyone inside:

```json
"effects": [ { "stats": { "pyrocube:speed": -30 }, "unless": { "stat": "pyrocube:cold_resistance", "min": 50 } },
             { "effect": "pyrocube:frostbite", "every": 100, "unless": { "stat": "pyrocube:cold_resistance", "min": 100 } } ]
```

* Stats are the source `region/<id>` ([stats §4.2](../stats/README.md#42-sources)), added on entry and
  removed on leave. Effects are applied every `every` ticks ([mechanics §4.15](../mechanics/README.md#415-status-effects)).
* `unless` makes environments a progression gate: gear with cold resistance opens the frozen peaks.
* Safe zones use the same mechanism with healing.

### 4.11 Temporary and scheduled regions

* **Scheduled regions** exist only while a feature flag is on
  ([registry §4.12](../registry/README.md#412-feature-flags)): an event arena, a seasonal area. Off,
  they are ignored by lookups.
* **Temporary regions** are created at runtime, not from content: a boss arena that locks players in
  during a fight (`entry: deny` for others, `leave: deny` for those inside), an area around a world
  event. `Regions.temporary(world, box, flags, owner)` returns a handle that removes it; it is never
  saved.

### 4.12 Death rules

What happens when a player dies is a region flag, `death`:

| Value | Effect |
|---|---|
| `keep` (default for hubs and islands) | nothing lost; respawn at the region's or world's spawn |
| `lose_money` | lose half of the game's main currency (capped), shown on the death screen. A virtual purse loses it (a sink); physical coins are dropped where the player died, for anyone to pick up ([economy §4.20](../economy/README.md#420-physical-currencies)) |
| `drop_items` | (PvP arenas) items flagged as droppable drop for the killer; others are kept |

* `respawn` sets where to respawn (the region's warp, the world spawn, the island).
* Persistent buffs can soften death rules (a buff that keeps the money,
  [stats §4.14](../stats/README.md#414-persistent-buffs)).
* Every death and what it cost is written to the ledger with the reason `death`: a `destroy` for
  virtual money and items, the value of the dropped coins for physical money.
* The values of `death` are the default set; a game adds its own and handles them in its code.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Region`, `Flag`, `Flags`, `Regions`, `RegionOwner`, the events, the index | `core:api` | `net.pyrocube.core.api.region` |
| Regions of a game's worlds | the game's module | `content/regions/<world>.json` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Each system keeps its own coordinates** | Combat, mobs, quests and the HUD would each describe the same caves differently. |
| **Checking every region on every lookup** | Fine with ten regions, slow with hundreds on a big map. The chunk index keeps lookups constant. |
| **Polygons and spheres** | More to write and to check, for maps built from rectangular areas. Boxes can be added to approximate any area. |
| **Rules stored in the world (marker blocks)** | Invisible to designers reading data, lost when a world is rebuilt. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Do regions need a visual editor (a staff wand that selects boxes and writes the JSON)? | a command that prints the box of a selection, to paste into the file |

## 8. Testing plan

* Overlaps: a high-priority arena inside a village wins its flags; equal priorities resolve deny over
  members over allow; unset flags fall back to the world.
* Index: a region spanning several chunks is found from each; a lookup in a chunk without regions
  returns the world region.
* Events: walking across a border fires one leave and one enter; moving inside does not; a cancelled
  enter puts the player back outside.
* `members`: an island member may build, a visitor may not; bypass permission allows staff.
