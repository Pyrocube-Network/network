# Custom items

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md),
[Storage](../storage/README.md) (inventories), [Mechanics](../mechanics/README.md) (abilities),
[Capabilities](../capabilities/README.md) (stored resources). **Code:** `core:api`, package
`net.pyrocube.core.api.item` (not written yet). Item definitions go in the game server modules, as
Java or as data files.

## 1. Purpose

Each game adds items vanilla does not have: a sword with a rarity, stats and an ability used with a
right click; armour whose full set gives a bonus; a drill
that stores energy and spends it; materials that stack; upgrades, prefixes and enchantments applied
to one copy. Players keep these items in their profiles, move between instances of the game with
them, and designers rebalance them after they have been handed out.

This design says what a custom item is, how it is defined (in Java or in data files), how the server
recognises it, how it is drawn (name, lore, model), what it carries (rarity, stats, modifiers,
abilities, stored resources), how it is saved, how the web API shows it, and what keeps players from forging
it.

The core (§4 to §19) is what every game with custom items uses. The parts after it (sets,
accessories, backpacks, sacks, wardrobe, skins, consumables, §20 to §26) are parts a game turns on,
with its own numbers; nothing in them names a game.

## 2. Requirements

| # | Requirement |
|---|---|
| I1 | An item is recognised from data only the server writes, never from its name, lore, material or model. |
| I2 | A change to a definition (name, lore, stats, abilities, look) reaches every copy that already exists, with no migration. |
| I3 | An item with per-copy state (modifiers, upgrade level, stored resources, a random roll) keeps it. |
| I4 | Identical stackable items stack; unique items never do. |
| I5 | An item whose definition is missing (removed, from another game, from a newer version during a rolling deploy) is kept unchanged, never destroyed. |
| I6 | A client cannot create or change a custom item, apart from the creative-mode case handled in §19. |
| I7 | Works with vanilla clients and one resource pack; no client mods. |
| I8 | Behaviour is written once and reused: an ability is a [mechanic](../mechanics/README.md) with parameters, not code inside one item. |
| I9 | Most items are data (definition files) that designers can write; unusual items can still be written in Java. |
| I10 | What the lore says is what the item does: stats in the lore and stats used in combat come from one function. |
| I11 | The definitions are listed by the [web API](../web-api/README.md), and inventories are readable there. |

## 3. Non-goals

| Not in this design | Who does it |
|---|---|
| The list of stats, what they do, the damage formula, mana | [stats and combat](../stats/README.md). Items only *carry* stats. |
| Running abilities: cooldowns, costs, triggers | [mechanics](../mechanics/README.md). Items *declare* their abilities. |
| When inventories are saved and loaded | [storage](../storage/README.md). This design says how stacks are stored in it (§17). |
| Building and hosting the resource pack | [resource pack pipeline](../resource-pack/README.md) |
| Stations, NPCs and menus that apply modifiers | [menus](../menus/README.md), [NPCs](../npcs/README.md), [economy](../economy/README.md). They use `Items.create` with new data (§14.3). |
| Crafting, recipes, loot tables, shops | their own designs. They create items through `Items.create`. |
| Machines and cables that charge items | [custom blocks and machines](../blocks/README.md), through the resource storage of [capabilities](../capabilities/README.md) (§11) |
| Lore that differs per player ("requires level 10" in red for one player only) | later, if needed (§30) |

## 4. The core rule

> **A stack holds what it is and its own state. Everything the player sees comes from the
> definition.**

```
ItemStack
 ├─ material              ┐
 ├─ item_model            │ drawn from the definition (and the copy's state) every time the
 ├─ item_name, lore       │ stack is created or refreshed: a cache of the definition,
 ├─ other components      ┘ never read back
 ├─ count                 ┐ belong to this stack: kept by every refresh
 └─ custom_data           ┘
     ├─ pyrocube:id    "pyrocube:flame_sword"   what it is: the only thing that says so (I1)
     ├─ pyrocube:uuid  only on unique items     this copy (§15)
     └─ its own state                           modifiers, level, stored resources, rolls (I3)
```

Two things follow from it.

* **Changing a definition reaches every copy** (I2). Copies are drawn again from the new definition
  when they are refreshed, which happens whenever they are loaded (§14.2).
* **Anything that must survive a refresh lives in `custom_data`.** Every other component is rewritten
  on refresh. State a player or a mechanic changes on one copy (energy spent, a prefix applied, an
  upgrade) is written to `custom_data`, and the definition shows it, in the lore or as the durability
  bar.

## 5. Anatomy of a stack

A flame sword with a prefix, an enchantment and two upgrade levels, saved (vanilla item NBT, as
Minestom's `ItemStack.CODEC` writes it):

```
{
  id: "minecraft:iron_sword",                                 the base material
  count: 1,
  components: {
    "minecraft:item_model": "pyrocube:flame_sword",
    "minecraft:item_name": {text: "Sharp Flame Sword", color: "gold"},
    "minecraft:lore": [ ... drawn lines, see §12 ... ],
    "minecraft:enchantment_glint_override": true,
    "minecraft:attribute_modifiers": [],
    "minecraft:tooltip_display": {hidden_components: ["minecraft:attribute_modifiers", ...]},
    "minecraft:custom_data": {
      "pyrocube:id": "pyrocube:flame_sword",
      "pyrocube:uuid": [I; 1288421107, -1534375391, -1925542541, 1058227366],
      prefix: "pyrocube:sharp",
      enchantments: {"pyrocube:keen": 3},
      level: 2
    }
  }
}
```

### 5.1 Components

| Component | Belongs to | Notes |
|---|---|---|
| material (`id`) | definition | Most client behaviour now comes from components. Choose the material for what the client still bases on it (§16). |
| `item_model` | definition | The model from the resource pack. Any material can show any model (§16). |
| `item_name` | definition and state | The name, coloured by rarity, with the prefix of a prefix modifier. Not `custom_name`: `item_name` is not shown in italics and is not what an anvil rename changes. |
| `lore` | definition and state | Generated (§12): stats, enchantments, abilities, stored resources, rarity line. |
| `max_stack_size` | definition | 1 for unique items and items with storage, the definition's stack size otherwise. |
| `enchantment_glint_override` | definition and state | On when the copy has an enchantment, or the definition asks for it. |
| `attribute_modifiers` | always empty | Our stats are not vanilla attributes (§8). The vanilla attack damage of the base material would otherwise show and mislead. |
| `tooltip_display` | definition | Hides what vanilla would add to the tooltip (attribute modifiers, unbreakable, vanilla enchantments). |
| `damage`, `max_damage` | drawn from state | Minestom has no vanilla durability. The durability bar shows one tank of stored resources (§11), or durability if a design adds it, both kept in `custom_data`. |
| `consumable`, `equippable`, `use_cooldown`, `tool`, `weapon`, ... | definition | How the vanilla client treats the item (eating, armour slots, the cooldown overlay). |
| `custom_data` | the stack | The only component kept by a refresh, with the count. |
| `custom_name` | not used | Players cannot rename custom items in this version (Minestom has no anvil). If renaming is added, the name must be stored in `custom_data`. |

### 5.2 Keys in `custom_data`

| Key | Type | On | Meaning |
|---|---|---|---|
| `pyrocube:id` | string | every custom item | The registry id. Without it, the stack is a vanilla item. |
| `pyrocube:uuid` | UUID (int array) | unique items | This copy: it never stacks, and can be tracked (§15). |
| `pyrocube:v` | int | items whose state layout has changed at least once | The version of the item's own state (§14.4). |
| `pyrocube:<name>` | any | any item | Reserved for systems that add data to any item (a "soulbound to player X" mark, for example). |
| `prefix` | string (modifier id) | items with a prefix | §9 |
| `enchantments` | compound: modifier id → level | enchanted items | §9 |
| `level` | int | upgradable items | §9 |
| `sockets` | list of string (modifier id or empty) | items with sockets | §9 |
| `rarity_up` | byte (boolean) | upgraded items | §9 |
| `storage` | compound: tank name → `{type, amount}` | items with stored resources | §11 |
| any other plain name | any | per definition | State specific to one Java definition (a random roll, a counter). |

The item's own keys have no namespace, so they never collide with the reserved `pyrocube:` keys.

## 6. Definitions

### 6.1 `CustomItem`: the contract

Every kind of item is a `CustomItem` in `Items.REGISTRY`:

```java
public interface CustomItem extends Keyed {
    /** The material and every component but custom_data, drawn from this copy's data. */
    ItemStack render(CustomData data);

    /** Whether every copy is one of a kind: it gets a pyrocube:uuid and never stacks. */
    boolean unique();

    /** The stats of a copy, before anything outside the item (§8). */
    default Map<Stat, Double> stats(CustomData data) { return Map.of(); }

    /** The abilities of a copy: its own and those its modifiers add (§10). */
    default List<Ability> abilities(CustomData data) { return List.of(); }

    /** The tanks of a copy, by name; none for most items (§11). */
    default Map<String, Tank> storage(CustomData data) { return Map.of(); }
}
```

The behaviour of an item is its abilities, run by the [mechanics](../mechanics/README.md) pipeline.
Items have no event hooks of their own: everything an item does when used, swung, worn or held is
an ability with a trigger.

### 6.2 `StandardItem`: what almost every item is

Writing `render` by hand for every item would repeat the same lore layout thousands of times.
`StandardItem` is the implementation of `CustomItem` for every item that is described by data:

| Field | Type | Default | Meaning |
|---|---|---|---|
| `id` | key | required | The registry id. |
| `name` | text | required | The name without colour: the rarity gives the colour. |
| `material` | material | required | The base material (§16). |
| `model` | key | the id's path in the game's namespace (`alpha:flame_sword`); the id itself for shared content | The `item_model` ([resource pack §4.1](../resource-pack/README.md#41-sources)). |
| `rarity` | rarity | required | §7 |
| `category` | category | required | §7 |
| `description` | list of text | none | Lines of lore under the stats, already wrapped. |
| `stats` | map stat → number | none | The base stats (§8). |
| `abilities` | list of abilities | none | §10 |
| `storage` | tanks by name: `{accepts, capacity, max_input, max_output}` | none | §11 |
| `bar` | tank name | the only tank | The tank the durability bar shows (§11). |
| `upgrades` | `{max, per_level: map stat → number}` | none | How many levels the item can get and what each adds (§9). |
| `sockets` | list of socket types | none | Gem slots (§9). |
| `set` | key | none | The armour set it belongs to (§10). |
| `unique` | boolean | true for weapons, tools, armour and accessories; false otherwise | §15 |
| `stack_size` | 1–99 | 64 for stackables | `max_stack_size` of a stackable item. |
| `glint` | boolean | false | Glint even without enchantments. |
| `flags` | set | none | `soulbound` (never traded or dropped), `untradeable`, `no_modifiers`. Enforced by the systems that move items (economy). |
| `components` | vanilla components | none | Extra components, in the format of the item NBT (`consumable`, `equippable`, ...). For what this table does not cover. |

`StandardItem` has a Minestom `Codec`, which reads data files, and a public encoder, which publishes
the definition for the web API (§18). Both are the same field list.

### 6.3 Data files

Definitions live as JSON files in the server module that uses them, packaged in its jar and deployed
with its code, so every instance of a game has exactly the same items:

```
beta/src/main/resources/content/items/
    swords.json          [ { "id": "pyrocube:flame_sword", ... }, ... ]
    materials.json
```

```json
{
  "id": "pyrocube:flame_sword",
  "name": {"text": "Flame Sword"},
  "material": "minecraft:iron_sword",
  "rarity": "legendary",
  "category": "sword",
  "stats": { "pyrocube:damage": 120, "pyrocube:strength": 40, "pyrocube:crit_chance": 10 },
  "upgrades": { "max": 5, "per_level": { "pyrocube:damage": 6 } },
  "abilities": [
    {
      "name": "Blink",
      "trigger": "right_click",
      "mechanic": "pyrocube:teleport_forward",
      "params": { "distance": 8 },
      "mana": 50,
      "cooldown": "2s",
      "description": [{"text": "Teleports you 8 blocks ahead."}]
    }
  ]
}
```

* `Items.loadContent("content/items")` reads every file of the folder from the jar with
  `StandardItem.CODEC` and `Transcoder.JSON`, and registers each definition. Gson, which the JSON
  transcoder uses, is already on the classpath through Minestom.
* **A file with errors stops the start**, with the file, the path in it and the problem
  (`swords.json: [3].abilities[0].params.distance: expected a number`). References to other content
  (the mechanic, the stats, the modifiers) are checked in the registry's validation step, all at once
  ([registry §4.6](../registry/README.md#46-validation)).
* Text is in Minecraft's JSON text format, which Minestom reads without any new dependency. MiniMessage
  (`<gold>Flame Sword`) is friendlier to write, but adds a dependency (§30, Q2).

### 6.4 Items in Java

The same item in Java, for content that is easier to write as code (generated variants, tests):

```java
public static final StandardItem FLAME_SWORD = Items.REGISTRY.register(
        StandardItem.builder("pyrocube:flame_sword", Component.text("Flame Sword"), Material.IRON_SWORD)
                .rarity(Rarity.LEGENDARY)
                .category(Category.SWORD)
                .stat(Stats.DAMAGE, 120).stat(Stats.STRENGTH, 40).stat(Stats.CRIT_CHANCE, 10)
                .upgrades(5, Map.of(Stats.DAMAGE, 6.0))
                .ability(Ability.builder("Blink", Trigger.RIGHT_CLICK, Mechanics.TELEPORT_FORWARD,
                                new TeleportForward.Params(8))
                        .mana(50).cooldown(Duration.ofSeconds(2))
                        .description(Component.text("Teleports you 8 blocks ahead."))
                        .build())
                .build());
```

An item whose look cannot be described by `StandardItem` (a map that draws its contents, a backpack
that lists what is in it) implements `CustomItem` directly, and follows the contract of §6.5.

### 6.5 The contract of `render`

| Rule | Why |
|---|---|
| Returns the material and every component except `custom_data`. Its count and any `custom_data` it sets are ignored. | `Items` sets the count and the `custom_data` (§14.1), so `render` cannot lose the id or the state. |
| **Deterministic:** the same data always gives an equal stack. | Two copies stack only when their components are equal (I4). |
| **No randomness.** Random rolls are made once, when the item is created, and saved in `custom_data`. | A random `render` would give a copy a different roll on every refresh. |
| **Pure and cheap:** no disk, no database, no player lookups. | It runs for every custom stack of every player who joins. |
| **Tolerant:** a missing key is read as its default, an unknown modifier is ignored, and data written by an older version never makes it throw. | Old copies exist forever (§14.4). If it throws anyway, the refresh keeps the stack unchanged (§14.2). |
| **Any thread.** | Inventories are decoded off the tick thread. |

A definition is shared by every copy and every thread. It has no fields that change
([principle 4](../README.md#principles-every-design-follows)).

## 7. Rarity and categories

**Rarity** says how valuable an item is. It gives the colour of the name and the last line of the
lore, and some modifiers give more stats on rarer items (§9).

Rarities are entries of a `rarities` registry, declared by each game in order from least to most
valuable, each with a name and a colour. A game that declares none gets the default set:

| Rarity | Colour |
|---|---|
| `common` | white |
| `uncommon` | green |
| `rare` | blue |
| `epic` | dark purple |
| `legendary` | gold |
| `mythic` | light purple |
| `special` | red |

A rarity upgrade (§9) moves a copy one step up; a rarity marked `fixed` (`special` in the default set)
does not move.

**Category** says what kind of item it is. It decides where the item's stats count (§8), which
modifiers can be applied to it (§9), whether it is unique by default (§15), and it is written in the
last lore line (`LEGENDARY SWORD`).

| Group | Categories |
|---|---|
| Weapons | `sword`, `bow`, `wand` |
| Tools | `pickaxe`, `axe`, `shovel`, `hoe`, `drill`, `fishing_rod` |
| Armour | `helmet`, `chestplate`, `leggings`, `boots` |
| Other equipment | `accessory` |
| Not equipment | `consumable`, `material`, `misc` |

Both lists are enums: they change with the code, and a new category is a decision about combat and
modifiers, not just a new line in a file.

## 8. Stats

**Stats are ids of the `stats` registry** ([stats and combat](../stats/README.md)): `pyrocube:damage`,
`pyrocube:strength`, `pyrocube:crit_chance`, `pyrocube:crit_damage`, `pyrocube:health`,
`pyrocube:defense`, `pyrocube:mana`, `pyrocube:speed`, and so on. A stat entry has its display name,
colour, symbol and whether it is a percentage, which the lore uses.

**The effective stats of a copy** are computed by one function, `ItemStats.of(stack)`:

```
base stats of the definition
 + prefix modifier         (its stats for the copy's rarity)
 + enchantments            (their stats for their level)
 + upgrade levels          (per_level × level)
 + socketed gems           (their stats)
```

Both the lore (§12) and the stats system (combat) call it, so the lore can never disagree with what
the item does (I10).

**Where stats count** is decided by the stats system from the category: weapons and tools in the main
hand, armour in its slot, accessories in the accessory bag. An item's stats do nothing elsewhere.

**Vanilla attributes are not used** for stats. They cannot express ours (crit chance, mana), Minestom
computes combat itself, and the client would show vanilla values in the tooltip. Every custom item has
empty `attribute_modifiers`, hidden from the tooltip.

## 9. Modifiers

Modifiers change one copy: they are what makes two flame swords different. They are entries of the
`modifiers` registry and are referred to by id in the copy's `custom_data`:

| Kind | On one copy | Stored | What it does |
|---|---|---|---|
| **Prefix** | none or one | `prefix: "pyrocube:sharp"` | Adds stats that depend on the copy's rarity, and a word before the name ("Sharp Flame Sword"). Applying a new one replaces the old one. |
| **Enchantment** | any number, each with a level | `enchantments: {"pyrocube:keen": 3}` | Adds stats per level, abilities per level (an on-hit effect is a `hit` ability, §10), or both. Turns the glint on. |
| **Upgrade level** | 0 up to the definition's `upgrades.max` | `level: 2` | Adds the definition's `per_level` stats for each level. |
| **Socket** | as many as the definition has sockets | `sockets: ["pyrocube:ruby", ""]` | A gem in a socket adds its stats. Each socket accepts some gem types. |
| **Rarity upgrade** | none or one | `rarity_up: true` | The copy counts as one rarity higher, for its colour, its rarity line and prefix stats. |

A modifier entry:

```java
public interface Modifier extends Keyed, Validated {
    ModifierKind kind();
    Component name();                              // "Sharp", "Keen", "Ruby"
    Set<Category> appliesTo();                     // which categories accept it
    int maxLevel();                                // 1 for prefixes and gems
    Map<Stat, Double> stats(int level, Rarity rarity);
    List<Ability> abilities(int level);            // empty for most
    Set<Key> conflicts();                          // enchantments that cannot be together
}
```

Modifiers are data too (`content/modifiers/*.json`), with the same codec and validation as items.

**Applying** a modifier is done by the system that offers it (an upgrade station, an NPC, a book item
used on the item), with `Items.create` on new data (§14.3). The checks are in one function,
`Modifiers.apply(stack, modifier, level)`, which refuses a modifier the category does not accept, a
level above the maximum, a conflict, or an item flagged `no_modifiers`. No system writes the keys of
§5.2 itself.

**An unknown modifier** (removed from the game) stays in the copy's data, unchanged, and has no
effect: no stats, no line in the lore. If the modifier comes back, the copy has it again
([principle 3](../README.md#principles-every-design-follows)).

## 10. Abilities

An ability is a [mechanic](../mechanics/README.md) bound to an item, with a trigger, parameters and
costs:

| Field | Meaning |
|---|---|
| `name` | Shown in the lore: "Ability: Blink". |
| `trigger` | What starts it: `right_click`, `sneak_right_click`, `left_click`, `sneak_left_click`, `hit`, `kill`, `damaged`, `held` (every few ticks while held), `worn` (while worn), `full_set`. See [mechanics §4.3](../mechanics/README.md#43-triggers). |
| `mechanic` | The id of the mechanic it runs: `pyrocube:teleport_forward`. |
| `params` | The mechanic's parameters, checked against its codec when the server starts. |
| `mana`, `resources` | What one use costs: mana from the player (stats system), and amounts of resources by type from the item itself (`{"pyrocube:energy": 500}`, §11). |
| `cooldown`, `cooldown_group` | Time before it can be used again, per player. Items can share a group so their abilities share a cooldown. |
| `description` | Lines of lore under the ability's name. |

The abilities of a copy are those of its definition, those its enchantments add for their level, and,
for armour, the `full_set` abilities once every piece of the same `set` is worn. Running them (finding
the ability for a trigger, checking the cooldown and the cost, the cancellable event, the mechanic) is
the [mechanics pipeline](../mechanics/README.md#45-the-pipeline). Items only declare them.

## 11. Stored resources

Some items hold resources and spend them: a drill that mines faster while charged, a jetpack, a
battery that charges other items, a helmet that charges itself in the sun, a cell of molten metal, a
wand filled with an essence. Which resources exist is content of each game
([capabilities §4.6](../capabilities/README.md#46-resource-types)); items only hold them.

| | |
|---|---|
| **Specification** (definition) | `storage`: named tanks, each with what it accepts (a resource type or a tag), `capacity`, `max_input` and `max_output` ([capabilities §4.8](../capabilities/README.md#48-tanks-the-storage-of-every-definition)). Upgrade levels can raise capacities. |
| **State** (copy) | `storage` in `custom_data`: tank name → type and amount, what it holds now. |
| **Spent by** | abilities with a `resources` cost (§10), and mechanics that drain over time (`worn`, `held` triggers). |
| **Filled by** | battery items, machines ([blocks §4.7](../blocks/README.md#47-resource-networks)), mechanics (a solar helmet). |

**The contract** is the capability `Capabilities.RESOURCES` ([capabilities §4.7](../capabilities/README.md#47-resourcestorage-the-standard-capability)), the same on items, machines
and entities, so a machine can charge an item and a battery item can feed a machine. The items system
registers its provider for every definition with a `storage`. Item stacks are immutable, so the
storage of an item is found where the item lies, and puts the changed stack back there
([capabilities §4.5](../capabilities/README.md#45-items-itemaccess)):

```java
ResourceStorage drill = Capabilities.RESOURCES.item(ItemAccess.hand(player, PlayerHand.MAIN));
long taken = drill.extract(energy, 50, false);   // the stack in the hand now holds 50 less
```

**Display:** a lore line per tank (`Energy: 12,000 / 50,000 ⚡`,
[capabilities §4.9](../capabilities/README.md#49-display)) and the durability bar, which shows the tank named
by the definition's `bar` (the only tank by default; no bar when there are several and none is
named). `max_damage` is a fixed 1000 and `damage` is `1000 − 1000 × stored ÷ capacity`, so the bar is
full when the tank is, and the client colours it from green to red. Vanilla does not let a damageable
item stack, so items with storage have a `max_stack_size` of 1.

**Stored resources never stack:** two copies with different contents must not merge, and two that
happened to hold the same amounts would split them wrongly when merged. Items with storage are not
stackable, whether or not they are unique.

## 12. Lore

`StandardItem.render` writes the lore from the definition and the copy's state, in a fixed order:

```
Sharp Flame Sword                        name: rarity colour, prefix of the prefix modifier
Damage: +144 (+6)                        stats from ItemStats.of, in the order of the stats registry,
Strength: +40 (+5)                       colour and format from each stat; what the modifiers add
Crit Chance: +10%                        is shown in brackets
                                         
Keen III                                 enchantments, by name and level
◆ Ruby  ◇                                sockets: filled and empty
                                         
Ability: Blink  RIGHT CLICK              each ability: name, trigger, description, costs, cooldown
Teleports you 8 blocks ahead.
Mana Cost: 50
Cooldown: 2s
                                         
Energy: 12,000 / 50,000 ⚡                stored resources, a line per tank, if any
                                         
Upgrade level 2 / 5                      upgrades, if any
Soulbound                                flags that matter to the player
LEGENDARY SWORD                          rarity and category, bold, in the rarity colour
```

* An empty block is left out, with its blank line.
* Numbers are formatted the same way everywhere, independent of the server's locale (`12,000`).
* Descriptions are written already wrapped, in the definition. The lore does not wrap text itself.
* The layout is one function, so every item of the network looks the same, and changing the layout
  changes every item at the next refresh.

## 13. Identity

```java
public static final Tag<String> ID = Tag.String("pyrocube:id");
```

Minestom's `Tag` api on an `ItemStack` reads and writes inside the `custom_data` component
(`ItemStack.withTag` and `getTag`), so the id is in `custom_data` without any code of ours.

`Items.kind(stack)` returns the definition of a stack: `REGISTRY.get(stack.getTag(ID))`. It returns
`null` for a vanilla item (no id) and for an unknown id, and never throws, even on a forged id
([registry §4.1](../registry/README.md#41-pyroregistry-one-kind-of-content)).

An item is **never** recognised by its display name, lore, material, `item_model` or
`custom_model_data` (I1). All of them are drawn by `render` and can change in any release.

## 14. Lifecycle

```
   Items.create(kind, state) ──► a drawn stack ──► an inventory
                                                        │
                                       saved in the member's inventory section (§17)
                                                        ▼
                                                     MongoDB
                                                        │ loaded on any instance of the game
                                                        ▼
                                   Items.refresh(stack): drawn again from today's definition
                                                        │
                                                        ▼
                         used: triggers ──► the mechanics pipeline runs its abilities (§10)
```

### 14.1 Creating

`Items.create(kind, state)`:

1. adds `pyrocube:id` to `state`;
2. adds a fresh `pyrocube:uuid` if `kind.unique()` and the state has none;
3. calls `kind.render(data)`, sets the count to 1 and sets `custom_data` to the data, last, so `render`
   cannot drop or change it.

Every custom item comes from `Items.create`: commands, shops, loot, quest rewards, crafting. A stack
built by hand with a `pyrocube:id` would skip the uuid and the drawing.

### 14.2 Refreshing

`Items.refresh(stack)` draws a stack again from today's definition:

| It keeps | It redraws | When the id is unknown | When `render` throws |
|---|---|---|---|
| `count` and `custom_data` | everything else | the stack is returned unchanged (I5) | the error is logged and the stack is returned unchanged |

**When it runs:** every time stacks come from storage (the inventory section when it is applied,
a container when it loads), and for any stack code kept from earlier. Not every tick, not on every
click: definitions only change when a server restarts with new content.

**Cost:** one `render` per custom stack when it loads, a few dozen per player per join. That is small
next to loading the player's documents.

**When a change reaches players:** at their next join on an instance running the new content. A
console command that refreshes every online inventory can be added for urgent fixes.

### 14.3 Changing the state of a copy

Stacks are immutable. To change a copy, take its data, change it, create the stack again and put it
back:

```java
CustomData data = held.get(DataComponents.CUSTOM_DATA).withTag(LEVEL, level + 1);
player.setItemInHand(hand, Items.create(kind, data).withAmount(held.amount()));
```

`create` keeps the id and the uuid already in the data. Modifiers, stored resources and upgrades are
changed through their own functions (`Modifiers.apply`, the item's `ResourceStorage`), which do this
and check the rules.

### 14.4 Changing the layout of the state

Copies written by every past version exist forever, so a definition must read all of them.

1. **Additive changes need nothing.** A new key read with a default works with old copies.
2. **Incompatible changes** (a key renamed, a meaning changed): add `pyrocube:v`, increase it, and
   make `render` and the code that reads the state handle every version.
3. **When reading old versions gets too costly:** add an `upgrade(CustomData)` step to `CustomItem`,
   called by `refresh` before `render`, whose result is saved in the stack. Not in this version.

### 14.5 Removing an item

* **Stop registering it.** Every copy keeps its data and its last drawn look, unchanged (I5). It has
  no abilities and no stats, and acts as a plain item of its base material. If the definition comes
  back, the copies work again.
* **Retiring it properly:** keep a definition registered under the same id that draws it as
  "Retired item" and, for example, exchanges it for something else. The id stays reserved forever
  ([registry §4.4](../registry/README.md#44-ids)). The web API shows retired definitions only when
  asked.

## 15. Stacking and uniqueness

Two stacks stack when they have the same material and equal components (`ItemStack.isSimilar`).
So:

| Kind | Its `custom_data` | Stacks | Examples |
|---|---|---|---|
| **Stackable** (`unique` false) | `pyrocube:id` and state every copy shares | yes, up to `stack_size` | materials, consumables, tokens |
| **Unique** (`unique` true) | `pyrocube:id`, `pyrocube:uuid`, per-copy state | never | weapons, tools, armour, accessories |
| **With storage** | as unique or stackable, plus `storage` | never (`max_stack_size` 1, §11) | drills, batteries, fluid cells |

* **Every unique item has a uuid from the day it is created.** It prevents stacking, and lets
  duplicated copies be found: the storage indexes the uuids of every member's items
  ([storage §4.3](../storage/README.md#43-indexes)), so two members holding the same uuid is one
  query. What to do about it belongs to the economy design.
* **Stackables stay stackable after a definition changes**: every copy in an inventory is refreshed
  together when it loads, and new copies are drawn by the same definition, because `render` is
  deterministic.
* **Choose stackable or unique before an item is given out.** Making a stackable kind unique later
  does not split the stacks that already exist.
* **Modifiers only go on unique items.** A stackable item with a modifier would be a different stack
  from its siblings, and the modifier would apply to the whole stack.

## 16. Look: models and the resource pack

* **`item_model`** (Minecraft 1.21.4 and later) lets any item use any model. Beta's
  `pyrocube:flame_sword` refers to `assets/beta/items/flame_sword.json` in the resource pack: the
  game's namespace, because ids are unique only within a game and the pack is one. Model ids follow item ids,
  so the model of an item is easy to find, and the [pack pipeline](../resource-pack/README.md) can list every model the
  registries need.
* **Not `custom_model_data` numbers.** They need a table of numbers, and override files for every
  base material that are shared by every item using that material. `item_model` needs neither.
* **The base material.** Most vanilla behaviour is now set with components: `consumable` (eating and
  drinking), `equippable` (armour slots), `tool`, `weapon`, `use_cooldown`, `max_stack_size`. Choose
  the material for what the client still bases on the material itself (a bow's drawing animation, for
  example), and set the rest with components. Otherwise, use a material whose vanilla behaviour does
  not get in the way.
* **Without the resource pack**, a model the client does not have shows as the missing texture.
  Whether the pack is required is for the resource pack design.

## 17. Persistence

Items are saved with the player's profile in MongoDB ([storage](../storage/README.md)), so they follow
the player to every instance of the game.

* **The inventory section** `pyrocube:inventory` (scope member, API category `inventory`) holds the
  player's containers: `main` (the 36 slots, the 4 armour slots and the off hand) and `ender`.
  Later containers (backpacks, an accessory bag, a storage menu) are more containers in the same
  section, or sections of their own systems, in the same format.
* **A container is stored as NBT** in a binary field, written with `ItemStack.CODEC`
  ([storage §4.5](../storage/README.md#45-encoding)), so stacks come back exactly. Saving looks up
  nothing in the registry, so it never fails because an id is unknown, and an unknown item is written
  back exactly as it was read (I5).
* **On load**, the section is applied to the player's live inventory when they spawn, and every stack
  goes through `Items.refresh`.
* **The index** of item ids and unique uuids is written with the containers, for queries without NBT
  ([storage §4.5](../storage/README.md#45-encoding)).
* **Containers placed in a world** (chests the network adds) keep their stacks, in the same NBT form,
  in their block's NBT, which PUMP stores with the chunk.
* **Items lying on the ground are not stored.** PUMP keeps only entities that have an `EntityCodec`.
  A dropped item is lost when its chunk unloads or the server stops, unless an item entity codec is
  added.
* **Between games:** profiles belong to one game, so an item of one game never appears in another
  unless a system moves it on purpose. Ids are unique only within a game
  ([registry §4.4](../registry/README.md#44-ids)): the same id can be another item in another game, so a system that moves
  items between games converts them to the target game's ids; it never copies a stack as it is.
* **Rolling deploys:** an instance still running older content sees a new item's id as unknown and
  keeps the stack unchanged; once it runs the new content, the item works.

## 18. In the web API

* **Definitions** are published to the `resources` collection by the registry
  ([registry §4.7](../registry/README.md#47-publishing-for-the-web-api)), and served at
  `/v1/resources/{game}/items` ([web API §6](../web-api/README.md#6-endpoints)). The public form of a
  `StandardItem` has: id, name (plain text and text component), material, model, rarity, category,
  description, base stats, abilities (name, trigger, description, mechanic id and parameters, costs,
  cooldown), tanks, upgrades, sockets, set, flags. A `CustomItem` written by hand publishes
  its id, its name and whatever its own encoder adds.
* **Modifiers** are published the same way, at `/v1/resources/{game}/modifiers`.
* **Inventories** are part of a profile in the web API, in the format community tools for Minecraft
  data already read: base64 of the gzipped NBT ([web API §6](../web-api/README.md#6-endpoints)).
  They are shown only if the player allows the `inventory` category.

## 19. Security

* **In survival and adventure mode the server is authoritative.** Minestom applies inventory clicks
  on the server, so a client cannot put a stack it does not have into its inventory.
* **Creative mode is the exception.** A creative client sends whole stacks
  (`CreativeInventoryActionEvent`) and the server accepts them, so a creative player could forge a
  `pyrocube:id`, modifiers, stored resources, anything. `Items.listen` cancels every creative action whose stack
  carries `pyrocube:id`. Staff get custom items through a give command. Staff with the
  node `pyrocube.creative.custom_items` ([permissions](../permissions/README.md)) are exempted.
* **`custom_data` is visible to the client.** The whole component is sent to the player, and can be
  read with advanced tooltips, a mod, or the web API. Nothing secret goes in it: hidden roll quality,
  loot seeds and anything players should not know stay on the server.
* **Abilities are checked on the server**: cooldowns, mana and stored resources are server state
  ([mechanics §4.6](../mechanics/README.md#46-cooldowns)). The client's cooldown overlay is only a
  display.
* **State changes go through checked functions** (`Modifiers.apply`, `ResourceStorage`, `Items.create`),
  never by writing `custom_data` keys directly.
* **The id is the only thing that makes an item custom.** A vanilla stack renamed to "Flame Sword" is
  a vanilla stack.

## 20. Sets

Armour pieces (and sometimes weapons) belong to **sets** that give bonuses when several pieces are
worn together.

```json
{
  "id": "pyrocube:ember_set",
  "name": {"text": "Ember Armor"},
  "pieces": ["pyrocube:ember_helmet", "pyrocube:ember_chestplate", "pyrocube:ember_leggings", "pyrocube:ember_boots"],
  "bonuses": [
    { "pieces": 2, "stats": { "pyrocube:strength": 20 } },
    { "pieces": 4, "name": {"text": "Flame Aura"}, "abilities": [ { "trigger": "worn", "mechanic": "pyrocube:area_damage", "interval": 20, "params": { "radius": 3, "base": 50 } } ] }
  ]
}
```

* Sets are entries of a `sets` registry. A piece belongs to at most one set.
* The stats system counts worn pieces of each set when equipment changes
  ([stats §4.2](../stats/README.md#42-sources)) and adds the reached bonuses as the source `set/<id>`.
  Ability bonuses are `full_set` passives of the mechanics system
  ([mechanics §4.8](../mechanics/README.md#48-passive-and-set-abilities)).
* The lore of each piece lists the set's bonuses, the ones reached highlighted, and the count
  ("Ember Armor (2/4)"). The count depends on the wearer, so it is drawn when the lore is refreshed for
  that player, never stored in the item.

## 21. Accessories

Accessories (talismans, rings) give stats from a dedicated **accessory bag**, not from a slot.

* The bag is a member section `pyrocube:accessories` holding a container of items (encoded like
  inventories, §17). Its starting size and how it grows (upgrades bought from an NPC, unlocked by
  progression) are settings of the game.
* Only items of category `accessory` can go in. Each accessory has a **family**
  (`pyrocube:speed_talisman` < `speed_ring` < `speed_artifact`); only the best of a family counts, and
  a duplicate shows "Duplicate, no effect" in its lore.
* **Power** (optional, the game's content gives the numbers): the bag's total power is the sum of a
  value per rarity of its counting accessories. The player picks a **power stone** in the bag's menu
  that turns power into stats (`strength: 0.5 per power`). This makes collecting many cheap
  accessories worthwhile.
* All of it is one stat source, `accessories`, recomputed when the bag or the chosen stone changes.

## 22. Backpacks and storage

Large storage does not live **inside** items. An item holding 54 items would make its NBT huge, be
sent to every client that sees it, and could be duplicated with everything inside.

* **Storage pages** are a member section `pyrocube:storage`: a list of pages, each a container of 9
  to 54 slots. Pages are unlocked by progression or bought.
* A **backpack** item is a key to a page: its `custom_data` holds `page: 3`, nothing else. Using it
  opens that page ([menus §4.12](../menus/README.md#412-storage-pages)). Losing the item (dropped,
  traded) does not move the contents: a backpack item is untradeable, and the page stays the
  member's.
* The **ender chest** is the same mechanism with its own pages, opened by ender chests and a
  `/storage` menu.
* Contents are saved with the member, encoded like inventories, and visible in the web API under the
  `inventory` category.

## 23. Sacks

Gatherers pick up thousands of the same materials. **Sacks** store them as counts, not stacks:

* A member section `pyrocube:sacks` holds `{ item id: count }` and the list of owned sacks
  (`pyrocube:mining_sack_large`). Each sack accepts a list of items (or a tag,
  [registry §4.10](../registry/README.md#410-tags)) up to a capacity per item.
* **Picking up** an item a sack accepts adds it to the count instead of the inventory (a setting per
  player, on by default). Gathering systems call `Sacks.offer(player, stack)` first, then the
  inventory.
* Only non-unique, stackable items can go in sacks (§15). Their data is discarded, which is safe
  because such items are identical by definition.
* Recipes, shops and quests can take materials from sacks as well as from the inventory
  ([recipes §4.9](../recipes/README.md#49-quick-crafting)).
* A sacks menu takes materials out into the inventory.

## 24. Wardrobe

The **wardrobe** keeps complete armour sets to swap with one click:

* A member section `pyrocube:wardrobe` with slots (2 at first, more with permissions or upgrades),
  each holding a head, chest, legs and feet item.
* Choosing a slot swaps the worn armour with the slot's contents in one tick, so no item exists twice
  or nowhere. It is not allowed in combat ([stats §4.15](../stats/README.md#415-combat-state-and-regeneration)),
  and has a 2 second cooldown.
* Items in the wardrobe count for duplicate detection and are visible in the API under `inventory`.

## 25. Skins

A **skin** changes how one copy looks without changing what it is:

* Skins are items of category `skin` that name the items they apply to and an `item_model` (and
  optionally a dye colour or an armour asset, [resource pack §4.7](../resource-pack/README.md#47-custom-armour)).
* Applying a skin (in a menu) consumes the skin item and records `skin: "pyrocube:flame_sword/inferno"`
  in the copy's `custom_data`. `render` uses the skin's model instead of the definition's.
* Removing it gives the skin item back. Skins are cosmetic: they never change stats, rarity or name
  (the lore shows "Skin: Inferno").
* An unknown skin (removed) is kept in the data and ignored by `render` (principle 3).

## 26. Consumables

Potions, food and boosters are items with a `consume` field:

```json
"consume": { "seconds": 1.6, "effects": [ { "buff": "pyrocube:strength_potion", "level": 3, "duration": "3m" } ], "remove": 1 }
```

* Eating or drinking uses vanilla's `consumable` component for the animation; the server applies
  the effects when `PlayerFinishItemUseEvent` arrives, never when the client says it started.
* Short effects become temporary stat sources; **persistent buffs** that last hours or days in real
  time are saved with the member ([stats §4.14](../stats/README.md#414-persistent-buffs)).
* A stronger buff of the same kind replaces a weaker one; a weaker one is refused with a message.
* Consumables that grant permanent things (a stat increase, an unlock) record it in their system's
  section, so consuming twice is checked against the limit there.

## 27. Origin and history

Each **unique** copy records where it came from, for support and for duplicate investigations:

```
"origin": { "source": "loot", "ref": "pyrocube:mobs/broodmother", "by": "069a…", "at": 1765101600000 }
```

* `source` is one of `loot`, `craft`, `shop`, `quest`, `staff`, `event`, `upgrade`; `ref` says which
  one. Written by `Items.create` from its caller and never changed afterwards.
* It is a few bytes, kept in `custom_data` because it must follow the copy through trades.
* It is **not** shown in the lore by default; staff see it with `/item info`, and players can choose
  to show "Obtained from: Broodmother" on their own items.
* The full history of a copy (owners, trades, upgrades) is the ledger for its uuid
  ([economy §4.5](../economy/README.md#45-the-ledger)), not the item.

## 28. Where the code lives

| What | Module | Package |
|---|---|---|
| `CustomItem`, `StandardItem`, `Items` (ID, REGISTRY, create, refresh, kind, listen, loadContent) | `core:api` | `net.pyrocube.core.api.item` |
| `Rarity`, `Category`, `ItemStats`, `Modifier`, `Modifiers`, the `RESOURCES` provider of items | `core:api` | `net.pyrocube.core.api.item` |
| The inventory section and the container codec | `core:api` | `net.pyrocube.core.api.item` |
| The call to `Items.listen`, and the freeze and validation of the registries | `core:api` | `PyroServer.start()` |
| Item and modifier definitions | `lobby`, `alpha`, `beta` | `src/main/resources/content/items/`, `content/modifiers/`, and Java in `net.pyrocube.<server>.item` |

Nothing goes in `core:internal`: the item system needs only Minestom. Storage of the inventory is the
storage system's.

## 29. Alternatives considered

| Alternative | Why not |
|---|---|
| **The whole look saved in the item, recognised by its name or lore** (the Bukkit habit) | A name can be forged or changed, so recognising by it breaks I1. A saved look freezes every copy as it was handed out, which breaks I2. |
| **`custom_model_data` numbers on a shared base material** | They need a table of numbers and override files per base material. `item_model` (1.21.4) does the same with an id. |
| **Our own `ItemStack` class, or a wrapper** | `ItemStack` is a sealed interface, and every Minestom api takes and returns it. A wrapper would have to be converted at every boundary. |
| **Every item written in Java, with its own `render`** | Thousands of items would repeat the lore layout, and designers could not write items (I9). `StandardItem` covers almost all of them; Java remains for the rest. |
| **Abilities written as code inside each item** | The same behaviour would be copied into every item that uses it, with its own bugs, and could not come from data files (I8). Mechanics are written once and given parameters. |
| **Event hooks on `CustomItem` (`onUse`, `onAttack`, ...)** | Abilities with triggers cover them and add cooldowns, costs, lore and observability. Two ways to give an item behaviour would split the system. |
| **Vanilla `attribute_modifiers` for stats** | They cannot express our stats (crit chance, mana), Minestom computes combat itself, and the vanilla tooltip would show the wrong numbers. |
| **Energy in a pool on the player instead of in each item** | A different game mechanic. "This drill holds energy" means the energy is in the copy, and it moves with the item (traded, stored, put in a machine). |
| **State outside the stack: a database row per unique item, the stack holding only its uuid** | The strongest protection against duplication, and every item could be tracked. But every `render` would need a database lookup, and items would no longer carry their own data. The uuid index of storage gives detection without it. Reconsider with the economy design. |
| **YAML for data files** | Friendlier to write, but a new dependency, while JSON is read by what Minestom already has. Easy to add later: the codecs stay the same. |

## 30. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Who writes item content: designers in files, programmers in Java, or both? | both: data files for content, Java for unusual items |
| Q2 | Text in data files: Minecraft JSON text or MiniMessage (a new dependency)? | JSON text |
| Q3 | Is lore that differs per player needed (requirements in red when not met)? | no. It means rewriting items in the packets sent to each player: a large piece of work. |
| Q4 | How are creative-mode staff trusted? | no creative action may carry a custom item, except for staff with `pyrocube.creative.custom_items` |
| Q5 | What happens to duplicated items once they are found? | detection only (§15); the economy design decides |
| Q6 | The list of stats and where accessories count | the stats and combat design |
| Q7 | Do items have durability that wears out, apart from stored resources? | no |

## 31. Testing plan

Unit tests in `core:api`, with test definitions registered under ids no other test uses:

* `create`, then the container codec, then `refresh`, gives a stack equal to the original.
* After the definition changes between save and load, `refresh` gives the new look with the same
  `custom_data` and count.
* A stack with an unknown id, and a copy with an unknown modifier, go through save, load and `refresh`
  unchanged, byte for byte.
* A `render` that throws: `refresh` returns the stack unchanged.
* `render` cannot drop the id: a definition whose `render` sets its own `custom_data` still produces a
  stack with the right id and state.
* Two stackable copies created from the same state are `isSimilar`; two unique copies are not, and
  their uuids differ. Items with storage have `max_stack_size` 1.
* `ItemStats.of` adds base, prefix (by rarity), enchantments, upgrades and gems, and the lore shows
  the same numbers.
* The lore of a reference item matches a stored expected text (a golden file), so layout changes are
  deliberate.
* `Modifiers.apply` refuses a wrong category, a level above the maximum, a conflict and
  `no_modifiers` items.
* The storage of an item passes the shared storage test ([capabilities §8](../capabilities/README.md#8-testing-plan))
  through `ItemAccess`, and the durability bar matches the tank named by `bar`.
* Data files: a valid file registers its items; a file with errors reports each with its file and
  path; a reference to an unknown mechanic or stat stops the start in validation.
* `kind` of a vanilla stack, and of stacks whose `pyrocube:id` is `""`, `"Not A Key!"` or an unknown
  id, is `null` without throwing.
* A creative action carrying a stack with `pyrocube:id` is cancelled; one with a vanilla stack is not.
