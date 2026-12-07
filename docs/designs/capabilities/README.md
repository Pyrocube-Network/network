# Capabilities

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md) (the `capabilities`
and `resource_types` registries, tags), the [worlds api](../../api/WORLDS.md) (blocks and their
NBT). **Code:** `core:api`, package `net.pyrocube.core.api.capability` (not written yet). **Used
by:** [items](../items/README.md) (stored resources), [blocks](../blocks/README.md) (machines,
cables, pipes), [mechanics](../mechanics/README.md) (costs paid by the source item),
[recipes](../recipes/README.md) (resources as inputs and outputs).

## 1. Purpose

Machines, cables, pipes, items and mobs keep asking each other what they can do: does the block on
this side store energy, can this pipe pull items out of that chest, can this wand be filled with
mana, will this tank take molten iron. The first drafts answered it for one resource only, energy,
with an `EnergyStorage` contract shared by items and machines. Every other resource a game wants
(fluids, mana, heat, the essences of a magic system) would have needed its own contract, its own
network, its own cost field and its own lore line, and a game built like a modpack adds resources
all the time.

This design does what NeoForge's capabilities do: one way to **expose an interface** (a capability)
on blocks, items and entities, and to **find it from outside** without knowing what the holder is.
Any system or game creates capabilities for its own interfaces. On top of it, one standard
capability, **resource storage**, covers everything that is an amount of something: a resource is
content (a registered type in a data file), not code, so a new resource needs no change to any
system.

## 2. Requirements

| # | Requirement |
|---|---|
| T1 | Any system or game can create a capability for any interface, without changing this system. |
| T2 | A capability is found on a block (and the side it is asked from), on an item stack where it lies, or on an entity, by code that does not know what the holder is. |
| T3 | A holder without the capability answers `null` cheaply; a lookup never throws, whatever the block, the item id (forged, unknown) or the entity. |
| T4 | A new resource (energy, a fluid, mana, heat) is a registered type in a data file: no system's code changes ([principle 14](../README.md#principles-every-design-follows)). |
| T5 | One storage contract and one kind of network for every resource, shared by items, blocks and entities, so a machine can charge an item and an item can feed a machine. |
| T6 | Capabilities hold no state of their own: what they show and change is the holder's saved data (item `custom_data`, block NBT, entity tags), which is saved, moved and kept when unknown as before ([principles 3 and 4](../README.md#principles-every-design-follows)). |
| T7 | A transfer never creates or destroys anything: a move takes from one storage exactly what it gives to the other, and no amount goes below 0 or above its capacity. |
| T8 | Lookups made every second by networks are cached, and the cache is dropped when the block changes. |
| T9 | Usable with `core:api` alone. |

## 3. Non-goals

| Not in this design | Who does it, or why not |
|---|---|
| Data attachments (NeoForge's arbitrary state on any object) | State already has a home: an item's `custom_data`, a block's NBT, a member's data sections ([Storage](../storage/README.md)). |
| Capabilities on chunks, worlds or profiles (an island's shared mana pool) | Not needed yet (Q4). |
| Transactions across more than two storages | §6: every move here is between two storages on one tick thread. |
| Fluids in the world: flowing, pouring, fluid blocks | A fluid here is an amount in a storage. Fluid physics is a non-goal of [blocks §3](../blocks/README.md#3-non-goals). |
| Cables and pipes: building networks, moving every second | [blocks §4.7](../blocks/README.md#47-resource-networks), with the contracts of this design. |
| Which resources exist | Each game, in its content files (T4); its note records them. |

## 4. Design

### 4.1 `Capability`: one interface, findable

```java
package net.pyrocube.core.api.capability;

/** An interface that blocks, items and entities can expose, found by key. A constant. */
public final class Capability<T> implements Keyed {
    /** Creates it and registers it in Capabilities.REGISTRY. A second capability with the key is an error. */
    public static <T> Capability<T> create(Key key, Class<T> type);

    /** Of the block at pos, asked from side (null: from no side, as a menu or a command does). */
    public @Nullable T block(Instance instance, Point pos, @Nullable BlockFace side);

    /** Of the stack where it lies; what the capability changes is put back through access (§4.5). */
    public @Nullable T item(ItemAccess access);

    public @Nullable T entity(Entity entity);

    public Key key();
    public Class<T> type();
}
```

* A capability is a constant of the system or the game that owns its interface:
  `Capabilities.RESOURCES` (§4.7) and `Capabilities.ITEMS` (§4.10) here, a game's own in its module
  (§4.11).
* Capabilities are entries of the registry `capabilities` (not published). The registry gives the
  rules every id has ([registry §4.4](../registry/README.md#44-ids)): unique, frozen after `onInitialize`, and
  a duplicate is an error, never an overwrite.
* **One object for the three kinds of holder.** NeoForge has a `BLOCK`, an `ITEM` and an `ENTITY`
  variant of each capability, each with a context type. Here the only context needed is the side of a
  block, and most capabilities exist on several kinds (a storage on a machine, on a drill, on a
  golem), so one constant is one name to remember (§6).

### 4.2 Providers

A **provider** answers a lookup for one capability on one kind of content:

```java
public final class Capabilities {
    public static final PyroRegistry<Capability<?>> REGISTRY = PyroRegistries.create("capabilities");

    public static <T> void forBlocks(Capability<T> cap, BlockProvider<T> provider, String... blocks);
    public static <T> void forItems(Capability<T> cap, ItemProvider<T> provider, String... items);
    public static <T> void forEntities(Capability<T> cap, EntityProvider<T> provider, String... entities);

    /** Drops what caches hold for pos (§4.4). */
    public static void invalidate(Instance instance, Point pos);
}

@FunctionalInterface public interface BlockProvider<T>  { @Nullable T get(BlockContext block, @Nullable BlockFace side); }
@FunctionalInterface public interface ItemProvider<T>   { @Nullable T get(ItemAccess access); }
@FunctionalInterface public interface EntityProvider<T> { @Nullable T get(Entity entity); }
```

* **Registered in `onInitialize`, by id**: a custom block's id or a vanilla block's
  (`minecraft:chest`), a custom item's `pyrocube:id` or a vanilla material, a custom entity's id
  ([mobs](../mobs/README.md)) or a vanilla entity type. A tag (`#pyrocube:machines`) names a
  group ([registry §4.10](../registry/README.md#410-tags)); tags are resolved when the registries freeze.
* **Several providers for one capability and one id are allowed.** They are asked in the order they
  were registered and the first that does not return `null` wins. So a system can add a capability to
  content it does not own (a game exposes a vanilla block's slots as `ITEMS`), and a provider can
  decline for one state of its holder (a multiblock gives its storage only once formed).
* **Content described by data gets its providers without code:** an item or a block definition with a
  `storage` field (§4.8) gets the `RESOURCES` provider from the items or blocks system, and a block
  with slots gets `ITEMS`.
* **Registering after the freeze throws**, as `register` does
  ([registry §4.5](../registry/README.md#45-lifecycle)). After the freeze the providers are in immutable maps:
  lookups never lock.
* **Validation** ([registry §4.6](../registry/README.md#46-validation)): a provider for an id that is neither
  registered nor vanilla is a problem, and the server does not start. A typo in an id must not turn
  into a machine that silently has no storage.

`BlockContext` gives a provider the instance, the position and the block (with its NBT and handler):
what it needs to build a view over the block's state.

### 4.3 Looking up

`cap.block(instance, pos, side)`:

1. If the chunk of `pos` is not loaded, `null`. A lookup never loads a chunk.
2. The block's id: the key of its handler for a custom block, its own key for a vanilla one.
3. The providers of `cap` for that id, in order; the first answer that is not `null`.

`item` and `entity` are the same, with the stack's `pyrocube:id` (or its material) and the entity's
custom id (or its type).

* **Cost:** two map lookups and the provider's call. A holder with no provider costs two lookups (T3).
* **Never throws for content** (T3): an unknown or forged item id is "no provider". A **provider that
  throws** is a bug: it is logged with the capability and the id, and the lookup answers `null`, so
  one broken machine does not stop a whole network.
* **An answer is a view for now.** What a lookup returns reads and writes the holder's data (T6), and
  is good for the current tick: the block can be broken, the stack moved, by the next one. Code that
  asks again every second keeps a cache (§4.4), not the answer.

### 4.4 Caches for blocks

Networks (cables, pipes) and machines ask the same positions every second. A cache keeps the answer
until the block changes (T8):

```java
/** The capability of one position, seen from one side, kept up to date. */
public final class BlockCapabilityCache<T> {
    public static <T> BlockCapabilityCache<T> of(Capability<T> cap, Instance instance, Point pos,
                                                 @Nullable BlockFace side, Runnable onInvalidate);
    public @Nullable T get();   // looked up again only after an invalidation
    public void close();
}
```

* `Capabilities.invalidate(instance, pos)` drops the cached answer of every cache of `pos` and calls
  their `onInvalidate`, which is how a network knows to rebuild
  ([blocks §4.7](../blocks/README.md#47-resource-networks)).
* **Who invalidates:** the blocks system, when a block is placed, broken, or gets another handler,
  and for every position of a chunk that unloads; and a provider whose answer changes for another
  reason (a multiblock forming or breaking calls it for its controller).
* Caches are kept per instance, by position; `close` removes one. A cache of a position whose chunk is
  not loaded answers `null`.

This is NeoForge's `BlockCapabilityCache`, for the same reason.

### 4.5 Items: `ItemAccess`

Minestom's item stacks are immutable, unlike vanilla's: a capability cannot change the stack it was
given. It is given **the place of the stack** instead:

```java
/** A stack where it lies: read it, put a changed copy back. */
public interface ItemAccess {
    ItemStack stack();
    void set(ItemStack stack);

    static ItemAccess slot(AbstractInventory inventory, int slot);
    static ItemAccess hand(Player player, PlayerHand hand);
    /** A stack in no slot: set keeps the change here, and stack() returns it. */
    static ItemAccess of(ItemStack stack);
}
```

* `set` writes to the slot at once. A storage on an item takes its data from `stack()`, changes it, and
  puts the new stack back with `set` ([items §14.3](../items/README.md#143-changing-the-state-of-a-copy)).
* The mechanics context gives the source of an ability as an `ItemAccess`
  ([mechanics §4.2](../mechanics/README.md#42-the-context)), so an ability can pay with its item's
  energy, mana or anything else.
* A provider gets the whole stack. Storages on items exist only on items that never stack
  ([items §11](../items/README.md#11-stored-resources)): sixteen batteries in one stack cannot hold
  sixteen different charges in one `custom_data`.

### 4.6 Resource types

A **resource** is anything kept and moved as a whole number of units: energy, water, molten iron,
mana, heat, a magic essence. Which resources exist is content of each game (T4):

```json
// content/resource_types/energy.json
[ { "id": "pyrocube:energy", "name": {"translate": "resource.pyrocube.energy", "fallback": "Energy"},
    "symbol": "⚡", "color": "yellow", "format": "number" } ]

// content/resource_types/fluids.json
[ { "id": "pyrocube:water", "name": {"text": "Water"}, "color": "#3f76e4", "format": "volume",
    "icon": "pyrocube:resource/water" },
  { "id": "pyrocube:molten_iron", "name": {"text": "Molten Iron"}, "color": "#d8af93",
    "format": "volume", "icon": "pyrocube:resource/molten_iron" } ]
```

| Field | Default | Meaning |
|---|---|---|
| `id` | required | The registry id. |
| `name` | required | Text or a translation key ([registry §4.13](../registry/README.md#413-translations)). |
| `symbol` | none | After amounts: `12,000 ⚡`. |
| `color` | `white` | Of its lore line and its bar in menus. |
| `format` | `number` | `number`: `12,000`. `volume`: 1000 units are one bucket, shown `1.5 B`, or `250 mB` under a bucket. |
| `icon` | none | An item model, for menus and the web API; without one, menus draw a bar in its colour. |

* The registry is **`resource_types`**, entry `ResourceType`, published so the web API can show what
  an item or a machine holds. It is not called `resources`: that is the collection of published
  definitions and the web API's `/v1/resources/...` path ([registry §4.7](../registry/README.md#47-publishing-for-the-web-api)).
* **Groups are tags**: `#pyrocube:fluids`, `#pyrocube:essences`. A tank, a cable or a recipe that takes
  "any fluid" names the tag.
* **Amounts are `long`.** Never fractions: rounding would create or destroy resources (T7). A game
  that wants finer amounts uses a smaller unit (`volume` already counts thousandths of a bucket).
* **Each fluid is its own type**, with no data of its own. A fluid that carries data (a potion with
  its effects) is Q2.
* **The network defines no resource.** The ids above are one game's choice
  (Project Alpha).

### 4.7 `ResourceStorage`: the standard capability

```java
/** Something that holds amounts of resources: a machine, a drill, a tank, a golem. */
public interface ResourceStorage {
    /** What it holds now, by type; types it holds none of are left out. Unmodifiable. */
    Map<ResourceType, Long> contents();

    default long stored(ResourceType type) { return contents().getOrDefault(type, 0L); }

    /** The most of type it can hold now: 0 if it takes none (or a tank holds another type). */
    long capacity(ResourceType type);

    /** Puts in up to amount of type; returns how much it took. With simulate, changes nothing. */
    long insert(ResourceType type, long amount, boolean simulate);

    /** Takes out up to amount of type; returns how much it gave. With simulate, changes nothing. */
    long extract(ResourceType type, long amount, boolean simulate);

    /** How networks use it for type: emptied, filled, or both after the others (§4.8). */
    default Role role(ResourceType type) { return Role.BUFFER; }

    enum Role { INPUT, OUTPUT, BUFFER }
}

public static final Capability<ResourceStorage> RESOURCES =
        Capability.create(Key.key("pyrocube:resources"), ResourceStorage.class);
```

It is the energy contract of the first draft with a type added to every call, and it replaces it.

**Rules every storage follows**, checked by one shared test (§8):

* `insert` and `extract` return a value between 0 and `amount`. A negative `amount` throws.
* `0 ≤ stored(type) ≤ capacity(type)` after every call, except what §4.8 keeps over a lowered
  capacity.
* `simulate` never changes anything, and a call with `simulate` followed by the same call without, in
  the same tick, gives the same result.
* **Sides:** a block's provider can answer with a different storage per side (a machine that takes
  energy from every side and gives molten metal only from below), or `null` for a side.

**Moving** between two storages always goes through one function, so T7 is proved once:

```java
/** Moves up to max of type from one storage to the other; returns what moved. */
public static long move(ResourceStorage from, ResourceStorage to, ResourceType type, long max);
```

It asks how much `from` can give (simulated), how much of that `to` takes (simulated), extracts that
for real, inserts it for real, and logs an error if the two real calls disagree (a storage breaking
the rules). Networks, machines charging an item in their slot, batteries and mechanics all use it.

### 4.8 Tanks: the storage of every definition

Writing `ResourceStorage` by hand for every machine and item would repeat the same rules thousands of
times. Item and block definitions describe their storage instead, and get it built:

```json
"storage": {
  "energy":  { "accepts": "pyrocube:energy",  "capacity": 20000, "max_input": 200, "role": "input" },
  "coolant": { "accepts": "#pyrocube:fluids", "capacity": 8000, "max_input": 1000, "role": "input" },
  "output":  { "accepts": "pyrocube:molten_iron", "capacity": 4000, "max_output": 1000, "role": "output",
               "sides": ["down"] }
}
```

A **tank** holds one type at a time, up to its capacity:

| Field | Default | Meaning |
|---|---|---|
| `accepts` | required | A type id, or a tag of types. |
| `capacity` | required | The most it holds. Upgrades can raise it (below). |
| `max_input`, `max_output` | the capacity; 0 for the direction its `role` does not use | The most one call to `insert` or `extract` moves. 0 closes that direction to the outside; the holder's own code (a machine using its recipe) is not limited by them. |
| `role` | `buffer` | What `ResourceStorage.role` answers for its type, for networks ([blocks §4.7](../blocks/README.md#47-resource-networks)): `output` tanks (a generator's energy, a melter's metal) are emptied, `input` tanks (a machine's energy) are filled, `buffer` tanks (batteries, tank blocks) take what is left over and give what is missing. |
| `sides` | every side | The block faces it is seen from. Items and entities have no sides. |

* **Tanks are named**, so the state stays right when a definition adds, removes or reorders tanks.
* **The state** is one compound, `storage`, in the holder's data: tank name →
  `{type: "pyrocube:molten_iron", amount: 1500}`; an empty tank is absent. Items keep it in
  `custom_data` ([items §11](../items/README.md#11-stored-resources)), blocks in their NBT
  ([blocks §4.6](../blocks/README.md#46-machines)).
* **Unknown data is kept** ([principle 3](../README.md#principles-every-design-follows)): a tank holding a
  type that is no longer registered, or a tank the definition no longer has, is kept unchanged, shows
  nothing, takes nothing and gives nothing. When the type or the tank comes back, it works again.
* **A capacity lowered by a new definition** (or a removed upgrade) keeps what is above it: the tank
  gives as usual and takes nothing until it is under its capacity again. Nothing is destroyed by a
  rebalance.
* **Capacity from upgrades:** the tanks of a copy or a machine are computed from the definition and
  the holder's state (upgrade levels, upgrade slots), like stats are
  ([items §8](../items/README.md#8-stats)), and cached until that state changes.
* `Tanks` (in `core:api`) is the one implementation: a `ResourceStorage` over the tank list, the
  `storage` compound and a function that writes the changed compound back (`ItemAccess.set` for an
  item, the block's NBT for a block). Java holders with unusual storage (a tank whose capacity follows
  the weather) implement `ResourceStorage` themselves.

### 4.9 Display

* **Lore:** one line per tank that shows something, in the type's colour:
  `Energy: 12,000 / 50,000 ⚡`, `Molten Iron: 1.5 / 8 B`. An empty tank that accepts a tag shows
  `Empty (8 B)` with the name of its tank. The layout is the items system's
  ([items §12](../items/README.md#12-lore)).
* **The durability bar** shows one tank of an item, chosen by its definition
  ([items §11](../items/README.md#11-stored-resources)).
* **Menus** of machines show each tank as a slot: the type's icon (or a bar in its colour), the
  amount in its name, filling as it changes ([menus §4.4](../menus/README.md#44-live-updates)).
* **The web API** shows the contents of stored items with the public form of their types.

### 4.10 `ItemSlots`: the second standard capability

Items cannot be a resource type: a unique sword has its own uuid and modifiers, stacks have a size
limit, and slots matter to menus. Moving items between blocks is the other capability every network
needs:

```java
/** Slots of item stacks seen from outside: a machine's slots, a storage block, a backpack. */
public interface ItemSlots {
    int size();
    ItemStack get(int slot);

    /** Puts as much of stack as fits in slot; returns what is left over. With simulate, changes nothing. */
    ItemStack insert(int slot, ItemStack stack, boolean simulate);

    /** Takes up to amount from slot; returns what it gave. With simulate, changes nothing. */
    ItemStack extract(int slot, int amount, boolean simulate);

    /** Whether slot can ever take stack from outside (an output slot takes nothing). */
    boolean accepts(int slot, ItemStack stack);
}

public static final Capability<ItemSlots> ITEMS =
        Capability.create(Key.key("pyrocube:items"), ItemSlots.class);
```

* NeoForge's item handler, for the same reason. Item pipes
  ([blocks §4.12](../blocks/README.md#412-item-transport)) use it, and so does anything a
  game adds that pulls from or pushes into an inventory (a hopper, a magnet).
* **Stacks move as themselves**: data, uuid and all, never redrawn or rebuilt (the pipes' rule).
* Provided by machines (input slots accept, output slots only give), storage blocks
  ([blocks §4.14](../blocks/README.md#414-storage-blocks)), and whatever else a game opens.

### 4.11 A new capability, a new resource

**A new resource needs only data** (T4). A game that adds heat writes `pyrocube:heat` in its
`content/resource_types/`, a `heat` tank in its furnaces' `storage`, a cable block that carries
`pyrocube:heat`, and a machine recipe that consumes it
([recipes §4.4](../recipes/README.md#44-machine-recipes)). The lore, the menus, the networks, the
costs of abilities and the web API work with it as they are.

**A new capability is an interface, a constant and providers**, all in the game's module. A game
whose rituals read the offerings on pedestals around an altar:

```java
public interface RitualFocus {
    ItemStack offering();
    void consume();
}

public static final Capability<RitualFocus> RITUAL_FOCUS =
        Capability.create(Key.key("pyrocube:ritual_focus"), RitualFocus.class);

// onInitialize
Capabilities.forBlocks(RITUAL_FOCUS, (block, side) -> new PedestalFocus(block), "pyrocube:pedestal");

// the altar, for each position of its pattern
RitualFocus focus = RITUAL_FOCUS.block(instance, pos, null);
if (focus != null) offerings.add(focus.offering());
```

The altar never knows what a pedestal is: another block (a game's display case) becomes a focus by
registering a provider.

### 4.12 Threads

* Lookups of blocks and entities, and what they return, run on the tick thread of the instance, like
  block hooks ([blocks §4.10](../blocks/README.md#410-block-hooks)). Item lookups run on the
  thread that owns the inventory (the player's tick thread).
* Providers are registered in `onInitialize`, and read from immutable maps afterwards: no locks.
* Storages are views used within one tick on one thread; they are not thread safe, and need not be.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Capability`, `Capabilities`, providers, `BlockCapabilityCache`, `ItemAccess` | `core:api` | `net.pyrocube.core.api.capability` |
| `ResourceType`, `ResourceStorage`, `Tanks`, `move`, `ItemSlots` | `core:api` | `net.pyrocube.core.api.capability` |
| The `storage` providers of items and blocks | `core:api` | the items and blocks systems |
| A game's resource types | the game's module | `content/resource_types/` |
| A game's own capabilities | the game's module | its own packages |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **One contract per resource** (`EnergyStorage`, `FluidStorage`, `ManaStorage`) | The first draft, for energy. Every new resource repeats a contract, a network, a cost field and a lore line, and a machine that uses three resources implements three interfaces (T4, T5). |
| **NeoForge's `BLOCK`, `ITEM`, `ENTITY` variants with a context type** (`BlockCapability<T, C>`) | The only context in use is the side of a block. One constant for the three kinds of holder is one name to remember, and a kind without a provider answers `null`. A context type can be added when a capability needs one. |
| **`instanceof` on the holder** (a machine's handler implements `ResourceStorage`) | Works only for blocks whose handler we wrote: no capability can be added to vanilla blocks or to another system's content, none can differ by side, and items and entities have no handler object of their own. |
| **Capabilities with their own saved state** (NeoForge's old attached capabilities) | A second place to save, in its own format, lost when the provider's code is missing. Holders already save their data (T6). |
| **Transactions** (Fabric's transfer API, NeoForge's newer transfer api) | They make moves between many parties atomic, with rollback. Every move here is between two storages, or within one holder, on one tick thread: simulate then do is enough, and much simpler. Add them if a move ever needs three parties at once. |
| **Items as one more resource type** | Items have per-copy data, stack limits and slots; an amount cannot hold a unique sword (§4.10). |
| **Fractional amounts** (`double`) | Rounding creates and destroys resources (T7). |
| **Fluid types with data** (a type and NBT, as vanilla fluids with components) | No game needs it yet (Q2). |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Can players choose which side of a machine takes or gives what (the side configuration of modpack machines)? | no: the definition's `sides` |
| Q2 | Fluids that carry data (potions as fluids)? | each fluid is its own type, without data |
| Q3 | Events for transfers (a quest "produce 10,000 energy")? | none: machines and generators fire their own events |
| Q4 | Capabilities on worlds or profiles (an island's shared mana pool)? | not in this version |
| Q5 | Do players expose `ITEMS` (their inventory) to other systems? | no: giving items goes through the items system's own functions |

## 8. Testing plan

* **Registration:** two capabilities with one key stop the start; a provider for an id no registry
  knows is a validation problem; registering after the freeze throws.
* **Lookups:** `null` for a holder with no provider, for a forged or unknown item id, and for a block in
  an unloaded chunk (which stays unloaded). With two providers, the first that answers wins, and the
  second answers when the first declines. A provider that throws gives `null` and one log line.
* **Caches:** placing or breaking the block, unloading its chunk and `Capabilities.invalidate` each
  drop the answer and call `onInvalidate` once; the next `get` looks up again.
* **The storage contract**, one test run against `Tanks` and every hand-written `ResourceStorage`:
  bounds, `max_input` and `max_output`, `simulate` changes nothing, simulate then do gives the same
  result, a negative amount throws.
* **Tanks:** a tank holding water refuses lava until it is empty; a tag accepts each of its types; a
  tank of an unknown type and a tank the definition dropped survive a save unchanged and come back
  with their definition; a lowered capacity keeps the excess and refuses inserts.
* **`move`** with random storages and amounts: what left `from` equals what arrived in `to`, always;
  nothing moves into a full storage.
* **Items:** a change through `ItemAccess.slot` is in the slot afterwards; a stack in `ItemAccess.of`
  keeps the change.
* **A resource from data alone** (T4): a test type registered from a data file only, held in a tank of
  an item and of a machine, moved by a cable that carries it, paid as an ability cost, shown in the
  lore and the menu, with no other code.
