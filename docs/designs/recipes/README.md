# Recipes and crafting

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md),
[Custom items](../items/README.md), [Menus](../menus/README.md),
[Skills §4.4](../skills/README.md#44-unlocks) (unlocks). **Used by:** [blocks](../blocks/README.md)
(machine recipes), [quests](../quests/README.md) (crafting objectives). **Code:** `core:api`,
package `net.pyrocube.core.api.recipe` (not written yet).

## 1. Purpose

Players turn materials into better items: nine cobblestone into compact cobblestone, a sword and
materials into its upgraded version, ore into ingots in a machine. Minestom has no crafting logic at
all. This design defines recipes as content, the crafting grid, how custom items are matched as
ingredients, how upgrade recipes keep an item's modifiers, unlocking, and machine recipes.

## 2. Requirements

| # | Requirement |
|---|---|
| A1 | Recipes are content, checked at start, published for the web API. |
| A2 | Ingredients can require counts per slot (32 of an item in one slot). |
| A3 | Custom items match by their id, never by their look. |
| A4 | Crafting is decided by the server: the result is computed and given by it, ingredients taken in the same tick. |
| A5 | Upgrade recipes can carry a unique item's state into the result. |
| A6 | Locked recipes cannot be crafted. |

## 3. Non-goals

* **Vanilla's recipes.** Only our content exists; a game that wants planks and sticks lists them.
* **Brewing and enchanting tables** with vanilla behaviour.

## 4. Design

### 4.1 Recipes

```json
{
  "id": "pyrocube:recipe/compact_cobblestone",
  "type": "shaped",
  "pattern": ["ccc", "ccc", "ccc"],
  "keys": { "c": { "item": "minecraft:cobblestone", "count": 16 } },
  "result": { "item": "pyrocube:compact_cobblestone", "count": 1 },
  "unlock": "pyrocube:recipe/compact_cobblestone"
}
```

| Type | Matching |
|---|---|
| `shaped` | the pattern anywhere in the grid (shifted), with each slot's count at least the key's |
| `shapeless` | the listed ingredients in any slots, each with its count |
| `machine` | §4.4 |

* An ingredient is an item id (custom or vanilla), a count, and optionally a requirement on the copy
  (`"min_level": 3`).
* `unlock` names the unlock key that must be present ([skills §4.4](../skills/README.md#44-unlocks));
  no `unlock` means always available.

### 4.2 Matching items

* A custom item matches by `pyrocube:id` (A3); a vanilla item by its material **and** the absence of
  `pyrocube:id`, so a custom item on a vanilla base never counts as the vanilla item.
* Other components are ignored, so items with different looks (before and after a refresh) match the
  same.
* Recipes are indexed by their set of ingredient ids, so finding the recipe for a grid is a lookup,
  not a scan of every recipe.

### 4.3 The crafting grid

* Right-clicking a crafting table opens a **crafting menu** using the vanilla crafting layout
  (`InventoryType.CRAFTING`), driven by the menus framework: the nine grid slots are input slots, the
  result slot is a button ([menus §4.3](../menus/README.md#43-input-slots)).
* After every change of the grid, the server finds the matching unlocked recipe and draws its result
  in the result slot, or nothing (A4, A6). A locked recipe shows a barrier with "Unlock this recipe
  through the Cobblestone collection".
* **Taking the result** takes the ingredients' counts from their slots and gives the result in the
  same tick. Shift-click crafts as many times as the grid and the inventory allow.
* Closing the menu returns the grid's items (menus rule).
* `ItemCraftEvent` fires for each craft: quests count it, the ledger records unique items created.

### 4.4 Machine recipes

```json
{
  "id": "pyrocube:recipe/smelt_iron",
  "type": "machine",
  "machine": "pyrocube:smelting",
  "inputs": [ { "item": "minecraft:raw_iron", "count": 1 },
              { "resource": "pyrocube:energy", "amount": 400 } ],
  "outputs": [ { "item": "minecraft:iron_ingot", "count": 1 } ],
  "ticks": 100
}
```

An input or an output is an item (`item`, `count`) or a resource (`resource`, `amount`), any type a
game registers ([capabilities §4.6](../capabilities/README.md#46-resource-types)); an input can name a tag
(`#pyrocube:fluids`). Resources are taken from the machine's own tanks and given into them, so a
melter's recipe has `{ "resource": "pyrocube:molten_iron", "amount": 144 }` as an output, and a
generator's has energy. A recipe whose outputs would not fit does not start.

Machines ([blocks §4.6](../blocks/README.md#46-machines)) list the recipe group they accept
(`pyrocube:smelting`) and run the first recipe whose inputs are present.

### 4.5 Upgrade recipes

A recipe can mark one ingredient as the **base** (`"base": true`): the result is created from the
base's state, so its prefix, enchantments, uuid and other data carry over (A5). Upgrading a flame
sword into an inferno sword keeps what the player invested in it. The ledger records the base's uuid
continuing as the result.

### 4.6 The recipe book and the recipe viewer

* A **recipe viewer** menu shows every unlocked recipe of an item (from its menu or `/recipe <item>`),
  with the ingredients drawn by the item system.
* The vanilla recipe book can also list unlocked recipes (Minestom's `RecipeManager` sends recipe
  displays with any item stacks), and clicking one fills the grid if the player has the ingredients.
  It is added once the menu works.

### 4.7 The forge

Some items take real time to make: a forge recipe takes its ingredients now and gives the result hours
later.

```json
{ "id": "pyrocube:recipe/refined_mithril", "type": "forge",
  "inputs": [ { "item": "pyrocube:mithril", "count": 160 } ], "money": 5000,
  "result": { "item": "pyrocube:refined_mithril" }, "duration": "6h" }
```

* The forge menu has slots (2 at first, up to 5 with progression). Starting a recipe takes the inputs
  and the money (a bundle, [economy §4.21](../economy/README.md#421-costs-and-payments)) in one tick, and stores `{ recipe, started, ends }` in the member section
  `pyrocube:forge`.
* The time is **wall-clock**: it runs while the player is offline. When it ends, the result is
  claimed from the forge menu (the player is told at join).
* Speed-ups: a consumable that removes time ([items §26](../items/README.md#26-consumables)), and a
  skill perk that shortens durations.

### 4.8 Salvaging

Unwanted gear becomes materials:

* A **salvage** table per item (or per category and rarity) gives materials and an **essence**
  currency used for upgrades ([economy §4.1](../economy/README.md#41-currencies)).
* Salvaging asks for confirmation for epic items and above, and refuses items with gems in sockets
  until the gems are removed.
* Salvaged unique items are destroyed in the ledger with the reason `salvage`.

### 4.9 Quick crafting

* The **quick craft** menu lists every unlocked recipe the player can make **now**, counting the
  inventory and sacks ([items §23](../items/README.md#23-sacks)); one click crafts once, shift crafts the
  maximum.
* Ingredients are taken from the inventory first, then sacks, in one tick.
* Recipes the player could make with one more ingredient are shown greyed, with what is missing.

### 4.10 Combining

An **anvil** menu combines an item with another to apply modifiers through `Modifiers.apply`
([items §9](../items/README.md#9-modifiers)):

* item + enchanted book → the enchantment on the item (the book is consumed);
* two books of the same enchantment and level → one book of the next level, up to a combine cap
  below the maximum level (the highest levels come only from rare drops);
* item + upgrade material → the next upgrade level.

The cost is money in the game's main currency (or vanilla experience levels, per game) by the result's level. The result is shown
before confirming, with its cost, and the combine is refused when `apply` refuses.

### 4.11 Brewing

* A **brewing** menu (custom, three bottle slots and an ingredient) makes potions: consumables with
  buffs ([items §26](../items/README.md#26-consumables)).
* Brewing recipes take a base potion and an ingredient, and give a potion of the next stage; modifier
  ingredients raise the level or the duration. Each step takes 20 seconds, done in the menu.
* A **brewing stand block** keeps brewing while the player is away, as a machine
  ([blocks §4.6](../blocks/README.md#46-machines)).

### 4.12 Recipe discovery

* Recipes appear in the recipe viewer as **"???"** until the player has obtained one of their
  ingredients at least once (from the collection counts or a section of seen items), so players
  discover them by playing.
* Locked recipes show their unlock condition ("Cobblestone Collection VII") instead of the
  ingredients.
* A toast announces a newly visible or unlocked recipe ([HUD §4.9](../hud/README.md#49-toasts)).

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Recipe`, matching, the crafting menu, the viewer, `ItemCraftEvent` | `core:api` | `net.pyrocube.core.api.recipe` |
| Recipes of a game | the game's module | `content/recipes/` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Vanilla recipe format and matching** | No counts per slot, no custom item ids, no unlocks. |
| **A custom 6-row crafting menu** | The vanilla layout is familiar and supports the recipe book. |
| **Matching by components** | Items would stop matching after a refresh changes their look (A3). |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | A "craft anywhere" menu (no table needed) | yes, from the profile menu, once unlocked |

## 8. Testing plan

* Shaped recipes match shifted patterns; counts below the key's do not match.
* A custom item on a cobblestone base is not cobblestone for recipes.
* Taking a result takes exactly the ingredients; shift-click crafts the right number of times.
* A locked recipe gives nothing.
* An upgrade recipe keeps the base's uuid and modifiers.
* Machine recipes consume their inputs, items and resources, and produce their outputs after their ticks.
