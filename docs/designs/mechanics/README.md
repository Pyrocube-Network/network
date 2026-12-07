# Mechanics and abilities

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md),
[Custom items](../items/README.md) (the main source of abilities),
[Capabilities](../capabilities/README.md) (costs paid by the source item),
[Storage](../storage/README.md) (long cooldowns), [stats and combat](../stats/README.md) (mana,
damage, the stats a mechanic scales with). **Code:** `core:api`, package
`net.pyrocube.core.api.mechanic` (not written yet). Mechanics specific to one game go in that game's
module.

## 1. Purpose

Items have abilities: right click a sword to teleport ahead,
left click a wand to shoot, hit a mob to set it on fire, wear a full set to regenerate. Many items do
the same thing with different numbers (teleport 8 blocks, teleport 12 blocks), and later armour sets,
mobs, blocks and quest rewards will want the same behaviours.

A **mechanic** is one behaviour, written once in Java, that takes parameters. An **ability** binds a
mechanic to a source (an item, a set) with a trigger, parameters, costs and a cooldown. This design
defines both, the triggers, and the one pipeline every ability goes through: cooldown, check, cost,
event, run, feedback.

## 2. Requirements

| # | Requirement |
|---|---|
| M1 | A behaviour is written once and used by many sources with different parameters. |
| M2 | An ability is data (mechanic id, parameters, costs): it can come from a data file and be listed by the web API. |
| M3 | Wrong parameters are found when the server starts, not when a player uses the item. |
| M4 | Cooldowns and costs are enforced by the server. The client's display is only a display. |
| M5 | Other systems can see and cancel an ability before it runs (regions forbidding teleports, anti-cheat) and see that it ran (quests counting uses). |
| M6 | One click runs at most one ability, even when the client sends several packets for it. |
| M7 | A refused ability (on cooldown, not enough mana, no target) costs nothing. |
| M8 | Abilities run on the tick thread of the player and never block. |
| M9 | Passive abilities (while held, while worn, full set) cost nothing for players who have none. |

## 3. Non-goals

| Not in this design | Who does it |
|---|---|
| Stats, mana as a resource, its regeneration, the damage formula | [stats and combat](../stats/README.md). Mechanics ask it for stats and for mana. |
| Mob AI and mob skills | [mobs](../mobs/README.md). Mob abilities reuse mechanics with the mob as the caster (Q2). |
| Where PvP or teleporting is allowed | [regions](../regions/README.md). They cancel the `AbilityUseEvent`. |
| A scripting language for designers | later, if data-file parameters are not enough (§8). |
| The action bar, which several systems want | [HUD](../hud/README.md). Feedback goes through its [action bar](../hud/README.md#42-action-bar). |

## 4. Design

### 4.1 Mechanic

```java
package net.pyrocube.core.api.mechanic;

/** One behaviour, with parameters. One instance per kind, shared by every ability using it. */
public interface Mechanic<P> extends Keyed {
    /** The parameters an ability gives this mechanic. Read from data files, checked at start. */
    Codec<P> params();

    /** Why it cannot run now (no target in range, ...), or null. A refusal costs nothing. */
    default Component refuse(MechanicContext context, P params) {
        return null;
    }

    /** Does it. Tick thread of the caster; must not block. */
    void run(MechanicContext context, P params);
}
```

* Mechanics are entries of the `mechanics` registry, with their parameters' codec. Their public form
  (id, name, the names of the parameters) is published for the web API.
* **Parameters are decoded once, at start.** An ability in a data file holds its parameters as raw
  data until the registry validation step ([registry §4.6](../registry/README.md#46-validation)),
  which finds the mechanic and decodes the parameters with its codec. A missing mechanic or a bad
  parameter stops the start, with the file and the path (M3). After validation, an ability holds a
  typed `P`, and the mechanic never parses anything when a player uses it.
* A mechanic is stateless, like every definition. What it creates (a projectile, a temporary effect)
  is an entity or a scheduled task, not a field of the mechanic.

### 4.2 The context

What a mechanic knows about one use:

```java
public interface MechanicContext {
    Player caster();
    Instance instance();
    Pos origin();                 // the caster's eye position and direction when triggered
    Ability<?> ability();         // what is running: its name, costs, source
    ItemStack source();           // the stack that holds the ability; AIR for sources that are not items
    EquipmentSlot slot();         // where the source is: main hand, a worn slot
    Entity target();              // for hit, kill and damaged; null otherwise
    Point block();                // the block clicked, for right clicks on a block; null otherwise
    double stat(Stat stat);       // the caster's current value of a stat (stats system)
    ItemAccess sourceAccess();    // the source where it lies: its capabilities, and replacing it
}
```

### 4.3 Triggers

| Trigger | Starts on | Notes |
|---|---|---|
| `right_click` | `PlayerUseItemEvent`, `PlayerUseItemOnBlockEvent` (main hand) | The client can send both for one click: at most one ability use per player per tick (M6). |
| `sneak_right_click` | the same, while sneaking | If the item has both, sneaking runs this one; if it has only `right_click`, that one runs whether sneaking or not. |
| `left_click` | `PlayerHandAnimationEvent` (main hand) | The client sends the attack, or the start of digging, before the swing. A swing in the same tick as an attack (which is `hit`) or the start of digging is not a left click. |
| `sneak_left_click` | the same, while sneaking | Same rule as `sneak_right_click`. |
| `hit` | `EntityAttackEvent` by the player | Abilities of the held item and of its enchantments. |
| `kill` | the death of an entity the player killed | The killer comes from the combat system, which tracks who dealt the last damage. |
| `damaged` | `EntityDamageEvent` on the player | Abilities of worn armour. |
| `held` | every `interval` ticks while in the main hand | `interval` is a field of the ability, 20 by default. |
| `worn` | every `interval` ticks while worn | |
| `full_set` | every `interval` ticks while every piece of a set is worn | Each piece declares the set ability; it runs once per set, not once per piece. |

* Only the **main hand** triggers click abilities. The off hand does not, in this version.
* **When a click ran an ability, the click's event is cancelled**, so the item's vanilla use (eating,
  drawing a bow, placing a block) does not happen as well. An ability can say `vanilla: true` to let
  it happen.

### 4.4 Abilities

```java
/** A mechanic bound to a source, with when it starts and what it costs. Immutable. */
public record Ability<P>(
        String name,                // "Blink": in the lore and the feedback
        Trigger trigger,
        Mechanic<P> mechanic,
        P params,                   // decoded at start (§4.1)
        int mana,                   // cost in mana, 0 for none
        Map<ResourceType, Long> resources, // cost taken from the source item's storage, by type
        Duration cooldown,
        String cooldownGroup,       // abilities with one group share their cooldown
        int interval,               // for held, worn and full_set
        boolean vanilla,            // let the click's vanilla action happen too
        List<Component> description) {}
```

**Where abilities come from**, today all through items ([items §10](../items/README.md#10-abilities)):
the item's own abilities, those its enchantments add for their level, and `full_set` abilities of
armour. The pipeline asks the item system for the abilities of a stack (`CustomItem.abilities(data)`),
so it does not need to know about modifiers. Later sources (mobs, blocks) give abilities the same way.

**The default cooldown group** is `<item id>#<ability name>`: each ability of each item has its own
cooldown, and two copies of an item share it, so holding two copies does not double the use rate.

### 4.5 The pipeline

Every ability use goes through the same steps, on the player's tick thread:

```
trigger (event or tick)
  └─ find the abilities of the source for this trigger (sneak variants first)
      └─ for each, in the order the source lists them:
          1. cooldown    not ready ──► feedback "Blink is on cooldown (1.2s)", stop
          2. refuse      mechanic.refuse(...) gives a reason ──► feedback with it, stop
          3. costs       not enough mana or resources ──► feedback "Not enough mana", stop
          4. AbilityUseEvent (cancellable)   cancelled ──► stop, silently (the canceller explains)
          5. take the costs, start the cooldown
          6. mechanic.run(context, params)
          7. AbilityUsedEvent (not cancellable), feedback "-50 Mana (Blink)"
```

| Order | Why |
|---|---|
| Cooldown first | the cheapest check, and the most common refusal while a player spams a click |
| `refuse` before costs | a use that cannot happen costs nothing (M7) |
| Costs before the event | listeners only see uses that would really happen |
| Event before taking costs | a cancelled use costs nothing (M7) |
| Costs and cooldown before `run` | a mechanic that throws does not become a free, unlimited ability |
| `AbilityUsedEvent` after `run` | quests count real uses; a separate event because counting must not depend on the order of listeners of the cancellable one |

**If `run` throws**, the error is logged with the player, the item and the ability, and the costs
stay taken. It is a bug to fix, not a path to optimise.

**At most one use per player per tick for clicks** (M6): the first click ability that runs in a tick
marks the tick, and later click triggers in the same tick are ignored.

### 4.6 Cooldowns

* **Per player, per cooldown group**, as the time when the group is ready again (`Instant`, wall
  clock). Wall-clock times keep their meaning when the player moves to another server.
* **In memory** for the player's session. Cooldowns of a minute or more are also saved, in the member
  section `pyrocube:cooldowns` ([storage §4.4](../storage/README.md#44-sections)), so leaving and
  joining again, or switching instance, does not reset them. Shorter ones are not saved: switching
  server takes longer than they last.
* **Shown to the client** with the `use_cooldown` component of the item (its cooldown group) and the
  set-cooldown packet, which draws the overlay on the item. This is a display only (M4): the server
  checks its own times.

### 4.7 Costs

| Cost | Taken from | Provided by |
|---|---|---|
| `mana` | the player's mana | the stats system: `Mana.has(player, n)`, `Mana.take(player, n)` |
| `resources` | the source item | `Capabilities.RESOURCES.item(sourceAccess())`, extracted type by type ([capabilities §4.7](../capabilities/README.md#47-resourcestorage-the-standard-capability), [items §11](../items/README.md#11-stored-resources)) |

* Every cost of an ability is checked before any is taken, then all are taken. Everything runs on the
  player's tick thread, so nothing can change in between.
* Cost reductions (a stat that lowers mana costs) are the stats system's: it is asked for the final
  cost.
* Later costs (health, coins, ammunition items) are more rows of this table.

### 4.8 Passive and set abilities

`held`, `worn` and `full_set` abilities run on a timer, not on an event. Scanning every player's
equipment every tick would cost something even for players with no passive ability (M9). Instead:

* Each player has a list of their **active passive abilities**, rebuilt when their equipment changes:
  `PlayerChangeHeldSlotEvent`, and changes to the main hand and armour slots of their inventory.
* A task per player runs the active ones at their `interval`, through the same pipeline (§4.5), so
  passives also respect cooldowns, costs and the events.
* A player with no passive abilities has an empty list and no work.

### 4.9 Events

| Event | When | Used by |
|---|---|---|
| `AbilityUseEvent` | before an ability runs; cancellable | regions (no teleport in a safe zone), anti-cheat, game rules |
| `AbilityUsedEvent` | after it ran | quests (`use_ability` objectives), statistics, achievements |

Both carry the player, the ability, the source stack and the trigger. They are Minestom events, fired
through the player's event node, so systems listen to them as to any other event.

### 4.10 Feedback

* **Refusals** tell the player why, on the action bar: "Blink is on cooldown (1.2s)", "Not enough
  mana", or the mechanic's reason.
* **Uses** show the cost: "-50 Mana (Blink)".
* The action bar is also where the stats system shows health and mana. Feedback is a
  flash of the [HUD's action bar](../hud/README.md#42-action-bar), so it does not fight with them.

### 4.11 Threads

Everything in the pipeline runs on the tick thread of the player's instance (M8). A mechanic that
needs the disk or the network (rare) uses the `...Async` methods and finishes in a scheduled task on
the tick thread.

### 4.12 Targeting

Most mechanics act on "something": the caster, a target, everything in an area. Instead of each
mechanic choosing in its own way, the parameter `targets` uses one shared **selector**:

| Selector | Picks | Parameters |
|---|---|---|
| `self` | the caster | |
| `target` | the entity the trigger is about (the one hit, the one looked at within `range`) | `range` |
| `nearest` | the closest valid entities | `radius`, `count` |
| `area` | every valid entity in a sphere around a point (caster, target, impact) | `radius`, `center` |
| `cone` | in front of the caster | `range`, `angle` |
| `line` | along the look direction, stopping at blocks | `range`, `width` |
| `chain` | jumps from the first target to the next closest, `count` times | `count`, `jump` |

* **Valid** means: alive, not the caster, not an NPC, a mob or a player that the region and PvP rules
  allow (§4.17), and not on the caster's side (party and co-op members are friends).
* A cap of 30 targets per selector keeps a cheap item from scanning a whole crowd.
* Selectors run on the caster's tick thread and use the instance's entity grid, not a scan of every
  entity.

### 4.13 Sequences

Abilities with several steps are built from mechanics without new code, with a few **flow
mechanics**:

```json
{ "mechanic": "pyrocube:sequence", "params": { "steps": [
    { "mechanic": "pyrocube:dash", "params": { "distance": 6 } },
    { "mechanic": "pyrocube:delay", "params": { "ticks": 5 } },
    { "mechanic": "pyrocube:repeat", "params": { "times": 3, "every": 4, "do":
        { "mechanic": "pyrocube:area_damage", "params": { "radius": 3, "base": 80, "targets": "area" } } } },
    { "mechanic": "pyrocube:chance", "params": { "chance": 0.25, "do":
        { "mechanic": "pyrocube:heal", "params": { "amount": 100, "targets": "self" } } } }
] } }
```

| Flow mechanic | Does |
|---|---|
| `sequence` | runs steps in order |
| `delay` | waits, on the scheduler, then continues |
| `repeat` | runs a step `times` times, `every` ticks |
| `chance` | runs a step with a probability (luck stats can raise it) |
| `if` | runs a step if quest-style conditions hold ([quests §6.2](../quests/README.md#62-conditions)): "target is undead", "caster below 50 % health" |

* The cost and cooldown are paid once, at the start. If the caster dies, leaves or changes world, the
  remaining steps are cancelled.
* Steps share the context, so a later step can use the entities an earlier one hit
  (`"targets": "previous"`).
* A validation step rejects sequences longer than 64 steps or with a total delay above 30 seconds.

### 4.14 Charged, channelled and toggled abilities

Three more triggers, for abilities that depend on time:

| Trigger | How it works | Example |
|---|---|---|
| `charge` | Holding right click charges (shown on the action bar, [HUD §4.11](../hud/README.md#411-glyph-bars)); releasing runs the ability with `charge` from 0 to 1, which parameters can scale with. | a bow-like staff: damage × (0.3 + 0.7 × charge) |
| `channel` | While right click is held, the ability runs every `interval` ticks and pays its cost each time. Taking damage above a threshold, moving too far or running out of mana stops it. | a healing beam |
| `toggle` | Right click turns it on or off. While on, it pays an upkeep per second and runs its effect. | a flame aura |

* "Holding" is detected from the item-use packets (start using, release), the same way vanilla bows
  are, so it needs the item to have a use animation (`consumable` with a long duration, or a bow
  base). The server never trusts a client-reported charge time: it measures from the packets it saw.
* Toggled abilities turn off when the item leaves the hand, on death and on server change.

### 4.15 Status effects

Custom effects (bleeding, burning, frozen, stunned, shielded) are entries of an `effects` registry
used by mechanics, items, mobs and regions:

```json
{ "id": "pyrocube:bleed", "name": {"text": "Bleeding"}, "icon": "pyrocube:hud/bleed",
  "max_stacks": 5, "stacking": "add_stacks_refresh_duration",
  "tick": { "every": 20, "mechanic": "pyrocube:damage", "params": { "type": "TRUE", "base": 10, "per_stack": 10 } },
  "stats": { "pyrocube:speed": -5 }, "per_stack": true, "harmful": true }
```

* An effect has a duration, stacks with a stacking rule (`refresh`, `add_stacks_refresh_duration`,
  `add_duration`, `strongest`), a tick behaviour (any mechanic) and stat changes (a stats source
  `effect/<id>`, [stats §4.2](../stats/README.md#42-sources)).
* `Effects.apply(entity, effect, level, duration, source)` works on players and mobs. A `cleanse`
  mechanic removes harmful effects; mobs can be immune to some.
* Active effects are shown on the HUD with their icon, stacks and seconds left
  ([HUD §4.3](../hud/README.md#43-sidebar) for players who enable it, and the action bar for the most
  important one). Mobs show their effects in the nameplate.
* Effects live in memory: they end when the player leaves the server. Buffs meant to last are
  persistent buffs instead ([stats §4.14](../stats/README.md#414-persistent-buffs)).
* `stunned` and `frozen` stop movement by setting the movement attribute to 0 and cancelling ability
  use; they have diminishing returns in PvP (each new stun within 10 seconds lasts half as long).

### 4.16 Visuals

Particles, sounds and display entities are parameters of mechanics, described once and reused:

* **Particle shapes:** `point`, `circle`, `sphere`, `line`, `helix`, `cone`, with particle type,
  count, colour and density. A mechanic's `visual` parameter names a shape and where to draw it
  (caster, target, impact, along a path).
* **Sound presets:** `pyrocube:sounds/fireball_cast` names a sound with volume and pitch range.
* **Display projectiles:** projectiles can be an `ItemDisplay` with a custom model
  ([resource pack](../resource-pack/README.md)) instead of a vanilla entity, moved by the server each
  tick with interpolation so they look smooth.
* **Budget:** particles are sent only to players within 48 blocks, and each player receives at most
  a fixed number of particle packets per tick; extra particles are dropped, never queued. A setting
  lets players reduce other players' particles.

### 4.17 Abilities against players

* Whether an ability may hit players is the region's `pvp` flag
  ([regions §4.2](../regions/README.md#42-flags)) at both the caster's and the target's position.
* Damage from abilities to players is multiplied by the PvP balance factors
  ([stats §4.16](../stats/README.md#416-pvp-balance)), so abilities tuned for mobs do not one-shot
  players.
* Crowd control (stuns, knockback, slows) on players is shortened by diminishing returns (§4.15).
* Movement abilities used to escape combat in PvP areas follow the `movement_abilities` flag, so
  arenas can forbid them.

## 5. The first mechanics

The general ones, in `core:api`, so every game can use them:

| Id | Parameters | What it does |
|---|---|---|
| `pyrocube:teleport_forward` | `distance` | Teleports the caster along their view, stopping before the first solid block and inside the world border. |
| `pyrocube:projectile` | `entity`, `speed`, `damage`, `gravity` | Shoots a projectile that damages the first entity it hits (through the combat system). |
| `pyrocube:area_damage` | `radius`, `damage`, `max_targets` | Damages entities around the caster or the target. |
| `pyrocube:heal` | `amount`, `radius` | Heals the caster, and allies within `radius`. |
| `pyrocube:effect` | `effect`, `duration`, `amplifier`, `on` (`self` or `target`) | Gives a vanilla potion effect. |
| `pyrocube:stat_boost` | `stat`, `amount`, `duration` | Raises a stat for a while (through the stats system). |
| `pyrocube:charge_items` | `resource`, `amount` | Moves up to `amount` of `resource` (a type or a tag) from the source item to the other items of the inventory that store it. |

Games add their own (`pyrocube:island_teleport` in alpha) in their modules.

**Safety rules for mechanics:** a movement never passes through solid blocks or out of the world
border; damage and effects go only to entities in the same instance, and to players only where PvP is
allowed (combat design); a mechanic never trusts a client position it did not check.

## 6. Example

A mechanic in Java:

```java
public final class TeleportForward implements Mechanic<TeleportForward.Params> {
    public record Params(double distance) {
        static final Codec<Params> CODEC = StructCodec.struct(
                "distance", Codec.DOUBLE, Params::distance,
                Params::new);
    }

    @Override
    public Key key() {
        return Key.key("pyrocube", "teleport_forward");
    }

    @Override
    public Codec<Params> params() {
        return Params.CODEC;
    }

    @Override
    public void run(MechanicContext context, Params params) {
        // walk along context.origin()'s direction up to params.distance(),
        // stop before the first solid block or the world border
        Pos target = ...;
        context.caster().teleport(target);
    }
}
```

Used by an item, in its data file ([items §6.3](../items/README.md#63-data-files)):

```json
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
```

## 7. Where the code lives

| What | Module | Package |
|---|---|---|
| `Mechanic`, `MechanicContext`, `Ability`, `Trigger`, `Mechanics.REGISTRY`, the events | `core:api` | `net.pyrocube.core.api.mechanic` |
| The pipeline, the trigger listeners, cooldowns, passives | `core:api` | `net.pyrocube.core.api.mechanic` |
| The general mechanics of §5 | `core:api` | `net.pyrocube.core.api.mechanic.builtin` |
| Mechanics of one game | the game's module | `net.pyrocube.<server>.mechanic` |

`PyroServer.start()` adds the trigger listeners, next to `Items.listen`.

## 8. Alternatives considered

| Alternative | Why not |
|---|---|
| **Abilities written as code inside each item** | The same behaviour copied into every item, and no abilities in data files (M1, M2). |
| **A scripting language (JavaScript, Lua) for designers** | Very flexible, but needs a sandbox, has a cost per call and is hard to debug and test. Parameters on Java mechanics cover most items. Reconsider when designers hit their limits. |
| **A composite mechanic (`sequence` of mechanics, conditions, delays) from the start** | A small language in JSON, with the same costs as scripting. Add it when several items need combinations that one mechanic does not give. |
| **Cooldowns stored on the item** | Every use would change the item, which sends an inventory update and breaks stacking; and two copies would have separate cooldowns. Cooldowns belong to the player. |
| **One event, cancellable, also used for counting** | Whether a use is counted would depend on the order of listeners and on later cancellations. |
| **Scanning equipment every tick for passives** | Work for every player every tick, even with no passive abilities (M9). |

## 9. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Can the off hand trigger abilities? | no |
| Q2 | Do mobs use mechanics (a boss casting `area_damage`)? | yes, answered by [mobs §4.3](../mobs/README.md#43-ai): the context accepts any living entity as caster; mobs have per-mob cooldowns and no mana. |
| Q3 | Are cost reductions and cooldown reductions stats? | the stats design decides |

## 10. Testing plan

* **Validation:** an ability naming an unknown mechanic, or with parameters its codec rejects, stops
  the start with the file and the path.
* **Pipeline order:** on cooldown, refused, too expensive, cancelled: nothing taken, no cooldown
  started; a successful use takes the costs, starts the cooldown, runs the mechanic once and fires
  `AbilityUsedEvent` once.
* **One use per tick:** a `PlayerUseItemOnBlockEvent` and a `PlayerUseItemEvent` in the same tick run
  the ability once.
* **Left click:** a swing after an attack in the same tick is a `hit`, not a `left_click`.
* **Sneak variants** win over the plain trigger only when the item has them.
* **Cooldown groups:** two copies of an item share their cooldown; two items with one group share it.
* **Long cooldowns** survive leaving and joining again; short ones do not need to.
* **Resource cost:** the source item loses each amount of its cost, and the changed stack is in its
  slot; with too little of any one, nothing is taken.
* **Passives:** a player with no passive abilities runs nothing; putting on the last piece of a set
  starts the set ability once, taking one off stops it.
* **A mechanic that throws** is logged, costs are kept, the server keeps running.
