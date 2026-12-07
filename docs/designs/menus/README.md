# Menus

**Status:** Draft, 2026-12-07. **Depends on:** [Custom items](../items/README.md) (drawing buttons).
**Used by:** almost every player-facing system: the profile menu, the quest log, the stats menu, API
settings, shops, trades, auctions, upgrade stations, machines, crafting, the punishment menu.
**Code:** `core:api`, package `net.pyrocube.core.api.menu` (not written yet).

## 1. Purpose

Games on Minestom are driven by menus: chest inventories whose items are buttons. Every system
needs them, and they are easy to get wrong: a missed click type lets a player take a button out of
the menu, an item placed in a menu is lost when it closes, a menu that is not refreshed shows a stale
balance. This design gives one framework for menus, and uses the vanilla **dialog** screens for what
chest menus do badly (text input, confirmations).

## 2. Requirements

| # | Requirement |
|---|---|
| U1 | No click of any kind can take a button out of a menu or put an item where it is not allowed. |
| U2 | Items a player puts into a menu (an upgrade slot, a trade) always come back if the menu closes without using them. |
| U3 | Menus show live data and refresh only what changed. |
| U4 | Long lists are paged; layouts are easy to read and change. |
| U5 | Text input and confirmations use the client's native dialog screens, not sign or anvil tricks. |
| U6 | A menu cannot be abused by click spam. |

## 3. Non-goals

* **Menus as data files.** Menus contain logic (what a button does), so they are code. Static
  information pages can be added as data later.
* **The look of the inventory background** (custom textures through the resource pack).

## 4. Design

### 4.1 A menu

```java
Menu profile = Menu.builder("Your profile", 6)
        .layout("#########",
                "#   s   #",
                "# q k c #",
                "#       #",
                "#########",
                "    x    ")
        .fill('#', Buttons.glassPane())
        .button('s', ctx -> Buttons.stats(ctx.player()), ctx -> Menus.open(ctx.player(), StatsMenu.of(ctx.player())))
        .button('q', ctx -> Buttons.questLog(), ctx -> Menus.open(ctx.player(), QuestLogMenu.INSTANCE))
        .button('x', ctx -> Buttons.close(), ctx -> ctx.close())
        .build();
```

* **Layout strings:** one string per row, one character per slot. Characters map to buttons or
  fillers, and `' '` is empty. Changing a layout is moving characters.
* **A button** has a function that draws its item for the player (any `ItemStack`, often drawn by the
  item system) and handlers per click type (left, right, shift, drop).
* **Pages:** a list area (a character used for list slots) is filled from a list, with previous and
  next buttons that appear only when there is another page (U4).
* **Back:** menus opened from another menu get a back button that reopens the previous one, with its
  page.

### 4.2 Opening and clicks

* `Menus.open(player, menu)` creates a Minestom `Inventory` of the right size with the title, draws
  every button and opens it. One menu per player at a time; opening another replaces it.
* **Every click in the menu's own slots is cancelled** in `InventoryPreClickEvent`, whatever its type
  (left, right, shift, number keys, swap with off hand, double click collect, drag, drop), then
  dispatched to the button if any (U1).
* **Clicks in the player's own inventory** are cancelled too, unless the menu allows them (menus that
  take items, §4.3). Shift-clicks from the player's inventory into the menu are always refused except
  into input slots.
* **Buttons are marked** with the tag `pyrocube:menu_item` in their `custom_data`. If a marked item
  is ever found in a player inventory (a bug elsewhere), it is removed and logged: a safety net, not
  the protection.

### 4.3 Input slots

Some menus take items: the item slot of an upgrade station, the sides of a trade, a machine's input.

* An **input slot** declares what it accepts (a predicate) and how many.
* Items put in input slots belong to the menu session until it ends. When the menu closes for any
  reason (closed, another menu opened, disconnect, server stop), every item still in an input slot
  goes back to the player's inventory, or to their **mailbox** if the inventory is full
  ([economy §4.7](../economy/README.md#47-mailbox)). Never to the ground (U2).
* A menu that consumes input items does it in the same tick as its effect (the upgrade is applied and
  the material is taken together).

### 4.4 Live updates

* A menu has a **state** object. When it changes (`ctx.refresh()`, or a refresh every second for
  timers), buttons are drawn again and only slots whose item changed are sent (U3).
* Menus that show data from other players or servers (auctions) reload it in the background and
  refresh when it arrives; they never block the tick thread.

### 4.5 Dialogs

Minecraft's dialog screens (Minestom's `Dialog`, shown with `player.showDialog`) are used for:

| Need | Dialog |
|---|---|
| Typing text: a search, an amount, a profile name | an input dialog |
| Confirming something costly: deleting a profile, buying for 10M coins | a confirmation dialog |
| Choosing among a few options: NPC dialogue choices | a multi-action dialog ([NPCs §4.4](../npcs/README.md#44-dialogues)) |

* The answer comes back as a `PlayerCustomClickEvent` with an id. The menu system gives every dialog
  a one-time id and accepts only answers to the dialog the player was shown, once, so a client cannot
  send answers to dialogs it never got (U5).
* After a dialog, the menu that opened it is opened again with its state.

### 4.6 Click spam

More than 20 clicks per second in a menu are ignored for the rest of the second, and a button can
have a cooldown (a buy button: once per 250 ms) (U6).

### 4.7 Threads

Menus run on the player's tick thread. Handlers that need storage or another server use the async
methods and refresh the menu when the answer arrives.

### 4.8 Data-driven menus

Information menus (an NPC's "about", a warp list, a help page) do not need Java. They are content in
`content/menus/*.json`:

```json
{ "id": "pyrocube:warps", "title": {"text": "Fast Travel"}, "rows": 4,
  "layout": ["#########", "# h m c #", "#       #", "####x####"],
  "buttons": {
    "h": { "item": "minecraft:oak_door", "name": {"text": "Hub"}, "action": { "type": "pyrocube:warp", "warp": "pyrocube:hub" } },
    "m": { "item": "minecraft:iron_pickaxe", "name": {"text": "Mines"}, "action": { "type": "pyrocube:warp", "warp": "pyrocube:mines" },
           "if": [ { "type": "pyrocube:unlocked", "key": "pyrocube:warp/mines" } ], "else": { "item": "minecraft:gray_dye", "name": {"text": "???"} } },
    "x": "pyrocube:close" } }
```

* Buttons show items (drawn by the item system when they name a custom item), with names and lore
  that can use [placeholders](../placeholders/README.md), and run **actions**:
  open a menu, run a command as the player, open a shop, warp, start a dialogue. Actions are
  registered types, like quest rewards, shared with holograms and dialogues
  ([holograms §4.7](../holograms/README.md#47-clicks)).
* `if` uses quest conditions; `else` is what to show when they fail.
* Data menus are entries of a `menus` registry, validated at start (unknown actions, layouts of the
  wrong size).

### 4.9 The menu item

* Every player has a **menu item** in the last hotbar slot (a nether star unless the game chooses
  another item). Right click opens the game's main menu; it is also `/menu`.
* It cannot be moved, dropped, put in containers or traded: clicks and drops of a stack tagged
  `pyrocube:menu_item` in that slot are cancelled, and the slot is restored at join and after death.
* Games choose what the menu item opens; the lobby opens the game selector.

### 4.10 Searching, sorting and filtering

List menus (auction results, the bazaar, collections, friends) get these as standard buttons:

* **Search:** an input dialog (§4.5); the list keeps the entries whose name contains the text,
  ignoring case and colours.
* **Sort:** a button cycling through the menu's sort orders (price, ending, rarity, name); right click
  reverses.
* **Filters:** buttons that cycle a filter's values (rarity: any, rare+, epic+...), shown in their lore.
* The state (search, sort, filters, page) is kept per player and menu for the session, so reopening
  the auction house returns to the same search.

### 4.11 Shared views

Some menus show something several players use at once: a co-op chest, a trade, a guild bank.

* A **shared view** is one `Menu` object for the shared thing, with several viewers. A change by one
  viewer redraws the affected slots for all viewers in the same tick.
* Changes are applied on the tick thread of the instance the thing belongs to, so two viewers clicking
  the same slot in the same tick are applied one after the other, never both.
* If the thing is stored outside the session (the guild bank), every change is an atomic operation in
  storage first, and the view redraws from its result.

### 4.12 Storage pages

One generic menu shows a page of items held in a section: backpacks, the ender chest, the accessory
bag, the wardrobe ([items §22](../items/README.md#22-backpacks-and-storage)).

* `StorageMenu.open(player, section, page)` lets the player move items freely between the page and
  their inventory, with the rules of the page (an accessory bag accepts only accessories).
* Changes are applied to the section's in-memory container, saved with the session like everything
  else.
* Arrows switch pages without closing; a page the player has not unlocked shows how to unlock it.

### 4.13 Custom backgrounds

With the resource pack, a menu can have its own background texture instead of grey slots:

* The title is a font glyph the size of the menu, shifted left with a negative space so it covers the
  chest texture ([resource pack §4.9](../resource-pack/README.md#49-menu-textures)), followed by the
  title text.
* The layout's fillers are then empty slots, so the art shows through; buttons stay normal items.
* Without the pack (development), the same menu falls back to its grey panes.

### 4.14 Sounds and feedback

* Clicks on buttons play a short click; refused actions play a low note and show the reason in the
  button's lore or the action bar, never only in chat.
* Buttons that take time (a purchase waiting for the database) show a "Processing..." item until the
  answer comes, and ignore clicks in between.
* Menus that change often (the bazaar) animate nothing: only the slots that changed are sent.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Menu`, `Menus`, buttons, layouts, pages, input slots, dialogs | `core:api` | `net.pyrocube.core.api.menu` |
| Menus of a system | that system | its own package |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Signs or anvils for text input** | Hacks with odd edge cases (anvil costs, sign editing packets). Dialogs exist for this. |
| **Allowing clicks by default and cancelling known bad ones** | One forgotten click type loses an item (U1). Everything is cancelled, then allowed explicitly. |
| **Dropping returned items on the ground when the inventory is full** | Items on the ground are lost when the chunk unloads (items are not saved). The mailbox is durable. |
| **Menus defined in data files** | Buttons need behaviour; data menus would grow a scripting language. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Should players be able to open menus with a hotbar item (a "menu" star in the last slot)? | yes, a fixed item in the last hotbar slot opens the profile menu; it cannot be moved or dropped |

## 8. Testing plan

* Every click type in the menu, and shift-clicks from the player inventory, leave both inventories
  unchanged unless a handler changes them.
* Items in input slots come back when the menu is closed, replaced, on disconnect and on server stop;
  with a full inventory they go to the mailbox.
* A refresh sends only changed slots; pages show and hide their buttons correctly.
* A dialog answer with an unknown or reused id is ignored.
* 30 clicks in one second run handlers at most 20 times.
