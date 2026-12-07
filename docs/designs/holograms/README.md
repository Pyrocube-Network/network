# Holograms

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md) (the `holograms`
and `hologram_lists` registries), [Menus §4.8](../menus/README.md#48-data-driven-menus) (actions)
and [§4.6](../menus/README.md#46-click-spam) (click rates), [Quests](../quests/README.md)
(conditions), [Resource pack](../resource-pack/README.md) (fonts, glyph widths). **Code:**
`core:api`, package `net.pyrocube.core.api.hologram` (not written yet). **Used by:**
[NPCs](../npcs/README.md) (names, dialogue lines with placeholders), [skills](../skills/README.md)
(leaderboard boards), and any system that shows something in the world: machine status, popups,
boards of a hub.

## 1. Purpose

Games show information in the world, not only on the screen and in menus: a leaderboard on the wall
of the hub, a board of the day's bounties, the name over an NPC, "Your island: level 42" over a
portal, a shop board with items and prices, the status above a machine. Players want to **use** them,
not only read them: turn the page of a leaderboard, click a bounty to accept it, click an item to buy
it. And most of them show something **per player**: your rank, your progress, your page.

Since 1.19.4, the client has **display entities**: text, items and blocks drawn at any position,
scale and rotation, with backgrounds, without hitboxes or gravity; and **interaction** entities:
invisible boxes that receive clicks. This design builds one hologram system on them: holograms as
content or from code, made of text, items and blocks, with per-player content, pages, and clicks that
run actions.

## 2. Requirements

| # | Requirement |
|---|---|
| V1 | A hologram is text, items and blocks placed in a world, as content or from code, changed and removed without touching the world's saved data. |
| V2 | Content can differ per player (values, conditions, pages, whole holograms for one player), and a player never receives another player's values. |
| V3 | Any element can be clicked, left and right, running an action from data or a handler in code; what was clicked is decided by the server from its own state. |
| V4 | Long lists are paginated, every player on their own page; turning a page costs packets, never new entities. |
| V5 | A hologram nobody sees costs nothing; per-player text is computed only for players in range and sent only when it changed. |
| V6 | Vanilla clients and the network's resource pack only; no mods. |
| V7 | Clicks are checked like menu clicks: reach, visibility, rate, and conditions again at the moment of the click. |

## 3. Non-goals

| Not in this design | Who does it, or why not |
|---|---|
| The screen: action bar, sidebar, titles, boss bars | [HUD](../hud/README.md) |
| Inventory menus and dialog screens | [Menus](../menus/README.md). A hologram's button can open either. |
| Typing text on a hologram | Dialog screens do text input ([menus §4.5](../menus/README.md#45-dialogs)). |
| Multi-part animated models (a boss built from display entities) | [mobs](../mobs/README.md), with their models. |
| Pictures drawn pixel by pixel (map screens) | Maps on item frames: a later design, if a game needs screens. |
| Holograms placed by players (a sign on an island) | A game can build them on this system with its own storage (Q1). |

## 4. Design

### 4.1 Elements and their entities

A hologram is a list of **elements**, each drawn by one display entity, plus an interaction entity
for the elements that can be clicked:

| Element | Entity | What it shows |
|---|---|---|
| `text` | `TextDisplay` | A text component: colours, fonts (icons of the pack), several lines with `\n`. Background colour and opacity, shadow, alignment, line width, seen through blocks or not. |
| `item` | `ItemDisplay` | An item stack: a custom item drawn by the item system ([items §4](../items/README.md#4-the-core-rule)) or a vanilla one, in a display context (`gui`, `ground`, `head`, ...). Can spin. |
| `block` | `BlockDisplay` | A block state, at any scale. |
| `row` | none | Elements side by side (§4.3). |
| `list` | none | Slots filled from a list, page by page (§4.6). |
| `space` | none | Vertical room. |
| a clickable element | `Interaction` | An invisible box around the element that the client sends clicks to (§4.7). |

**Common fields** of every element:

| Field | Default | Meaning |
|---|---|---|
| `name` | none | To refer to it from actions and code (`"name": "bounties"`). |
| `at` | stacked (§4.3) | Its place, in blocks, from the hologram's top centre: `[x, y]` in the hologram's plane. |
| `scale` | 1 | A number, or `[x, y, z]`. |
| `billboard` | the hologram's | `fixed`, `vertical`, `horizontal`, `center`: how it turns toward the viewer. |
| `brightness` | the world's light | A fixed light level, so a board in a dark cave stays readable. |
| `visible_if` | always | Conditions of the quest system ([quests §6](../quests/README.md#6-building-blocks)), per viewer (§4.5). |
| `on_click`, `on_left_click` | none | The action of a right click (or any click, without `on_left_click`) and of a left click (§4.7). |
| `hover` | none | How it looks while the viewer is aiming at it: `{ "background": "#60ffffff" }`, `{ "glow": "yellow" }` (§4.8). |
| `hitbox` | from its size | `[width, height]` of its interaction box, when the estimate (§4.7) is not right. |
| `cooldown` | 250 ms for elements with an action | Time before the same viewer can click it again. |

### 4.2 Holograms as content

```json
// content/holograms/hub.json
[ {
  "id": "pyrocube:mining_board",
  "position": [4.5, 72, -12.5],
  "facing": 180,
  "range": 32,
  "elements": [
    { "text": {"text": "Top Miners", "color": "gold", "bold": true}, "scale": 1.5 },
    { "text": {"text": "You: #{leaderboard_rank:pyrocube:mining}"}, "visible_if": [
        { "type": "pyrocube:skill_level", "skill": "pyrocube:mining", "min": 1 } ] },
    { "name": "top", "list": { "type": "pyrocube:leaderboard", "board": "pyrocube:mining" },
      "rows": 10,
      "entry": { "text": {"text": "{rank}. {name}  {value}"} },
      "on_click": { "type": "pyrocube:view_profile", "player": "{entry.player}" },
      "hover": { "background": "#40ffffff" } },
    { "row": [
        { "text": {"text": "◀"}, "on_click": { "type": "pyrocube:page", "list": "top", "move": -1 } },
        { "text": {"text": "{page:top} / {pages:top}"} },
        { "text": {"text": "▶"}, "on_click": { "type": "pyrocube:page", "list": "top", "move": 1 } } ] }
  ]
} ]
```

* Holograms are entries of the `holograms` registry, loaded from `content/holograms/<world>.json`
  of the game's module, and spawned when their world opens. They are **never stored in the world**:
  PUMP does not see them, so moving one is editing its file, as with NPCs
  ([NPCs §4.1](../npcs/README.md#41-npc-definitions)).
* References are validated at start ([registry §4.6](../registry/README.md#46-validation)): actions and their
  parameters, condition types, list types, the elements a `page` action names, layouts that need a
  fixed facing (§4.3).
* `range` is how far players see it (32 blocks by default), and how far per-player work is done for
  them (§4.9).

### 4.3 Layout and facing

* **Stacked by default:** elements go from the top down, each under the previous one, centred, with
  the hologram's `line_height` (0.3 blocks by default, times the element's scale) between lines. A
  `text` with several lines takes their height.
* **`row`** puts elements side by side, centred as a group, with `gap` between them. **`at`** places an
  element anywhere in the hologram's plane.
* **Facing:** a hologram turns toward each viewer (`billboard: center`, the default) or faces one
  direction (`facing`: a yaw in degrees, the billboard becomes `fixed`).
* **Rows and `at` need a fixed facing.** A turning element turns around its own centre, so elements
  side by side would cross each other as the viewer walks around. Validation refuses a turning
  hologram with a row or an `at` off the centre line.
* Offsets are display **translations** of entities that all stand at the hologram's position, so
  moving a hologram is one teleport per entity, interpolated by the client
  (`posRotInterpolationDuration`) when it moves smoothly (attached holograms, §4.10).

### 4.4 Placeholders

Any text of a hologram, a dialogue line or an NPC name can include values of the viewer:

| Placeholder | Value |
|---|---|
| `{player}` | the player's name |
| `{money}`, `{money:pyrocube:gems}`, `{bank:pyrocube:coins}` | the game's main currency held, any currency held, a bank balance ([economy §4.21](../economy/README.md#421-costs-and-payments)) |
| `{skill:pyrocube:mining}` | a skill level |
| `{leaderboard_rank:pyrocube:mining}` | the player's rank on a leaderboard ([skills §4.7](../skills/README.md#47-leaderboards)) |
| `{quest:pyrocube:spider_trouble:kill_spiders}` | an objective's progress ("7/10") |
| `{reputation:pyrocube:villagers}` | a reputation tier name ([NPCs §4.8](../npcs/README.md#48-reputation)) |
| `{page:<list>}`, `{pages:<list>}` | the viewer's page of a list of the hologram, and the number of pages (§4.6) |
| `{entry.<field>}` | a field of the list entry an element shows (§4.6) |

* Placeholders are registered by the systems that own the values
  (`Placeholders.register(key, (player, argument) -> String)`), so this system names none of them.
  An unknown placeholder is a validation problem.
* They are resolved on the tick thread when the text is drawn, and become **plain text**: a value can
  never inject formatting, click events or another placeholder.
* A placeholder can be **conditional**: `"if": [...]` on a text, as on dialogue lines, picks another
  text when the conditions fail.

### 4.5 Per-player content

Each element is either **shared** or **per viewer**, decided from its definition:

* **Shared:** no placeholder, no condition, not in a list. One entity whose content every viewer
  sees, sent once. Most of a hologram is shared.
* **Per viewer:** it has a placeholder, `visible_if`, or a list slot. One entity too, but its content
  (the text, the item stack) is sent **to each viewer separately**: after Minestom spawns the entity
  for a viewer (`updateNewViewer`), the system sends that viewer a metadata packet for the entity with
  only the content entry, resolved for them. The entity's own (shared) content stays empty and is
  never changed afterwards, so Minestom never resends something over the per-viewer content.
* **Only changes are sent:** the system keeps, per viewer, the last content it sent for each
  per-viewer element, and sends a packet only when the newly resolved content differs (V5).
* **Hidden for a viewer:** an element whose `visible_if` fails for a viewer is sent empty (no text,
  air), and its interaction entity is not shown to that viewer: its rule of viewers excludes them.
* **A whole hologram** with `visible_if`, or created for one player (`Holograms.spawnFor`), uses
  Minestom's rule of viewers (`updateViewableRule`) on all its entities: players who do not meet it
  never receive them at all. The rule is checked again when the quest system reports a change for the
  player, as NPCs do ([NPCs §4.2](../npcs/README.md#42-npc-entities)).

Per-viewer content is never put in shared metadata, and a test captures the packets of two players
to prove that neither ever receives the other's values (V2).

### 4.6 Lists and pages

A `list` element shows entries from a **list type**, `rows` at a time:

```java
/** Where a list's entries come from. Registered by the system that owns them. */
public interface ListType<P> extends Keyed {
    Codec<P> params();                            // "board": "pyrocube:mining", checked at start
    boolean shared();                             // the same entries for every viewer?
    Duration refresh();                           // how long fetched entries are kept
    CompletableFuture<List<Entry>> entries(@Nullable Player viewer, P params);
}

/** One entry: the fields its template and actions can use ({entry.name}, {entry.player}). */
public record Entry(Map<String, String> fields) {}
```

* **List types** are entries of the `hologram_lists` registry, added by systems: skills add
  `pyrocube:leaderboard`, quests could add `pyrocube:bounties`, a game its own. This system names
  none of them.
* **Shared lists** (a leaderboard) are fetched once for all viewers, asynchronously, and kept for their
  `refresh`. **Per-player lists** (my active quests) are fetched per viewer, from data already in
  memory.
* **Slots are fixed.** A list of 10 rows has 10 slot elements, spawned with the hologram, built from
  the `entry` template. A page fills slot *i* with entry `page × rows + i`; a slot with no entry is
  sent empty and cannot be clicked. Turning a page sends new content to the slots, per viewer: no
  entity is spawned or removed (V4).
* **The page is per viewer**, kept in memory while they are in range, starting at the first page. It
  is clamped when the list shrinks (the viewer on page 5 of 4 sees page 4). It is forgotten when they
  leave the range (Q2).
* The `pyrocube:page` action (`move: -1`, `move: 1`, or `to: 0`) changes a list's page for the
  clicker. `{page:<list>}` and `{pages:<list>}` show where they are.
* **An entry's fields fill the template and the actions:** `{entry.name}` in its text,
  `"player": "{entry.player}"` in its action. A field fills an action **parameter**, which the
  action's codec decodes and checks; it is never pasted into a command line, so an entry cannot run
  anything the action does not allow.

### 4.7 Clicks

* **Interaction entities** carry the clicks. Each clickable element (one with `on_click` or
  `on_left_click`, or a list slot whose template has them) gets one, sized to the element: the
  estimated width of its text (the widths of the glyphs of the default font and the pack's fonts,
  which the pack build writes to a table, [resource pack §4.4](../resource-pack/README.md#44-fonts-for-the-hud)),
  or the size of its item or block, times its scale; `hitbox` overrides it.
* A right click arrives as `PlayerEntityInteractEvent` and a left click as an attack
  (`EntityAttackEvent`) on the interaction entity. Both are cancelled for anything else: an
  interaction entity cannot be damaged.
* **Boxes are axis-aligned**, so on a hologram facing a diagonal, or with buttons close together,
  boxes can overlap. When a click lands on a box that overlaps another clickable element's, the server
  casts a ray from the player's eye along their view, against the real rectangles of the elements in
  the hologram's plane, and takes the first one it crosses.
* **Checks, in order** (V7); a failed one ignores the click, silently:
  1. the element is shown to this player now (the hologram's and the element's conditions, the slot
     has an entry on their page);
  2. same instance, and the box within reach: 6 blocks from the eye, with the server's positions;
  3. the click rate of menus (20 a second, [menus §4.6](../menus/README.md#46-click-spam)) and the element's
     `cooldown`;
  4. the action's own conditions, checked again now: a button shown when they held may be clicked
     after they stopped holding. A failure here is told to the player ("You need Mining 10").
* **Actions** are the action types of data-driven menus ([menus §4.8](../menus/README.md#48-data-driven-menus)):
  open a menu or a shop, start a dialogue, warp, run a command as the player, plus `pyrocube:page`.
  One registry of actions serves menus, holograms and dialogues.
* **In code**, a button takes a handler instead: `(HologramClick click) -> ...`, with the player, the
  element, the entry of a list slot, and the click type.
* `HologramClickEvent` (cancellable) fires before the action, so quests can count clicks and regions
  can forbid them.

### 4.8 Hover

An element with `hover` changes while the viewer aims at it: a brighter background, a glow on an
item, a coloured text.

* Players within 8 blocks of an interactive hologram are tracked: when they turn their head
  (`PlayerMoveEvent` with a new view), at most every 2 ticks, the server casts the same ray as for
  clicks (§4.7) and finds the element they aim at.
* The hover look is sent to that viewer only (per-viewer content, §4.5), and taken back when they aim
  away. Other players see nothing.
* Players farther away, or near holograms with no `hover`, cost nothing (V5, Q3).

### 4.9 Range, viewers and refresh

* **Who receives the entities:** display and interaction entities are auto-viewable, so Minestom
  sends them to players who have the chunk in view, filtered by the visibility rules (§4.5); each
  display entity's `view_range` makes the client stop drawing it beyond `range`.
* **Who gets per-player work:** only viewers within `range`. A hologram's viewers in range are kept up
  to date when players move between chunks, so the work is found without scanning all players.
* **When per-player content is resolved again:**
  * when the viewer comes into range, and on page changes and hovers;
  * when a system says the value changed: `Holograms.refresh(player)` (a quest objective progressed,
    a purchase changed the purse), which redraws the per-viewer elements of every hologram they see;
  * on the hologram's `refresh` timer (10 seconds by default), for values that change without
    anyone saying so. Timers are staggered across holograms so they do not all run in one tick.
* **A hologram nobody is in range of does no work** (V5): its entities exist, but nothing is
  resolved or sent.

### 4.10 Holograms from code

```java
public final class Holograms {
    public static final PyroRegistry<HologramDefinition> REGISTRY = PyroRegistries.create("holograms");
    public static final PyroRegistry<ListType<?>> LISTS = PyroRegistries.create("hologram_lists");

    /** A hologram in an instance, until it is removed or the instance closes. */
    public static Hologram spawn(Instance instance, Pos pos, HologramDefinition definition);

    /** A hologram only player sees. */
    public static Hologram spawnFor(Player player, Instance instance, Pos pos, HologramDefinition definition);

    /** A hologram that rides entity and follows it; removed with it. */
    public static Hologram attach(Entity entity, HologramDefinition definition, double height);

    /** Resolves again the per-viewer elements of every hologram player sees (§4.9). */
    public static void refresh(Player player);
}

public interface Hologram {
    void teleport(Pos pos);
    void page(Player viewer, String list, int page);
    /** Removed after duration: popups ("+50 coins", a damage number). */
    void expireAfter(Duration duration);
    void remove();
}
```

* `HologramDefinition` is what the JSON decodes to, and has a builder for code:
  `HologramDefinition.builder().text(...).button(text, handler).list(type, params, rows, entry).build()`.
* **Attached holograms** ride an entity as passengers, so they move with it in the client without one
  teleport per tick: the names of NPCs ([NPCs §4.2](../npcs/README.md#42-npc-entities)), a mob's
  nameplate, a pet's name.
* **Holograms of a block** (the status over a machine, "Working: 42%") are created by the block's
  `onLoad` and removed by its `onUnload` and `onBreak`
  ([blocks §4.10](../blocks/README.md#410-block-hooks)).
* Holograms from code are never saved: their owner creates them again when it needs them.

### 4.11 Threads and limits

* Holograms live on the tick thread of their instance: spawning, resolving per-viewer content,
  clicks and hovers. Lists are fetched asynchronously and their entries applied on the tick thread.
* **Limits** per instance (configurable): 2000 hologram entities, and 200 per-viewer packets per player
  per second. A hologram over the first is refused when spawned, with an error naming it; packets over
  the second wait for the next tick. The server's metrics count hologram entities and per-viewer
  packets ([servers §4.13](../servers/README.md#413-health-and-metrics)).

### 4.12 Editor

In development (`PYRO_DEV=true`), like the NPC editor
([NPCs §4.11](../npcs/README.md#411-npc-editor)): `/hologram create <id>`, `/hologram move`,
`/hologram face`, `/hologram line add|set|remove` change a content hologram where the player stands,
and **write its content file**, formatted for review.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Holograms`, `Hologram`, `HologramDefinition`, `ListType`, `Placeholders`, the editor | `core:api` | `net.pyrocube.core.api.hologram` |
| List types and placeholders of a system | that system | its own package |
| Holograms of a game | the game's module | `content/holograms/<world>.json` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Armour stands with custom names** (the old way) | One line per entity, no scale, background, alignment, items or blocks, and a name tag that shows through walls. Display entities are made for this. |
| **One entity per element per viewer** | Simple per-viewer content, but entities grow with the viewers (a 15-line board seen by 40 players is 600 entities). One entity with per-viewer content packets costs one entity per element (§4.5). |
| **Packet-only entities** (no Minestom `Entity`) | The cheapest for the server, but clicks on entity ids Minestom does not know need a packet listener of our own, and viewing by chunk, view distance and unloading would have to be written again. Reconsider if the entity limit (§4.11) is ever reached. |
| **Spawning and removing entities to change pages** | Flicker, and packets for every entity on every page turn. Fixed slots change only their content (§4.6). |
| **One interaction box for the whole hologram, and a ray cast for every click** | Fewer entities, but a box around a whole board also catches clicks meant for blocks behind it, and every click would need a ray cast. A box per clickable element names the element directly; the ray cast is only for overlaps (§4.7). |
| **Placeholders spliced into commands** | A value with spaces or slashes could change the command. Entry fields fill typed action parameters (§4.6). |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Can players place holograms (island signs, shop boards)? | no; a game can add them with its own storage |
| Q2 | Is a viewer's page remembered after they walk away? | no: back to the first page |
| Q3 | Is hover tracking affordable in a busy hub? | only within 8 blocks of holograms with `hover`, at most every 2 ticks per player; measure before turning it on for the hub |
| Q4 | Should damage indicators ([stats §4.8](../stats/README.md)) move onto popups of this system? | yes, once it exists: `spawnFor` and `expireAfter` cover them |

## 8. Testing plan

* A content hologram appears at its position when its world opens, is not in the world's saved data,
  and moves when its file changes and the server restarts.
* **Per player:** two players see their own placeholder values; captured packets show neither receives
  the other's. Re-adding a viewer, and a change of a shared element, never overwrite per-viewer
  content.
* **Only changes:** resolving a per-viewer element to the same text sends nothing.
* **Conditions:** an element or a hologram with `visible_if` is shown only to players meeting it, and
  appears or disappears when their quests change; a hidden button cannot be clicked.
* **Pages:** two players on different pages of one list; next and previous; empty slots are empty and
  not clickable; a list that shrinks clamps the page; turning a page spawns no entity.
* **Clicks:** out of reach, wrong instance, hidden, too fast, or failing the action's conditions:
  nothing runs; a valid click runs the action once and fires `HologramClickEvent` once. With
  overlapping boxes, the element in front of the player's view is the one clicked.
* **Entries fill parameters:** an entry field with spaces and slashes reaches the action's parameter as
  text and cannot change what the action does.
* **Cost:** a hologram with no player in range resolves nothing; a player leaving the range gets no
  more packets for it.
* **Attached** holograms follow their entity and are removed with it; **popups** are removed after
  their duration.
* **Validation:** an unknown action, list type, placeholder, or a row on a turning hologram stops the
  start with the file and the path.
