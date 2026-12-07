# Stats and combat

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md),
[Custom items](../items/README.md) (item stats), [Regions](../regions/README.md) (where PvP is
allowed), [HUD](../hud/README.md) (the action bar). **Used by:** [mechanics](../mechanics/README.md)
(mana, damage), [mobs](../mobs/README.md), [skills](../skills/README.md) (stat rewards),
[quests](../quests/README.md) (kills). **Code:** `core:api`, package `net.pyrocube.core.api.combat`
(not written yet).

## 1. Purpose

Minestom has no vanilla combat: no damage, no armour, no health regeneration, no death screen logic
beyond what a server writes. Games want more than vanilla, and each wants its own numbers: health in
the hundreds or thousands, defense, strength, critical hits, mana for abilities, speed, stats for
gathering (mining speed, fortune), or a game close to vanilla with 20 health and no mana. This design
gives the mechanism and a default set; each game registers the stats it uses and can replace the
damage formula.

This design defines **stats** (what they are, where their values come from, how a player's total is
computed and kept up to date), the two **resources** (health and mana), the **damage formula** shared
by players and mobs, the **combat flow** from a hit to a kill, and how all of it is shown.

## 2. Requirements

| # | Requirement |
|---|---|
| C1 | A player's stats come from many sources (base, held item, armour, accessories, skills, temporary boosts) and are added up in one place. |
| C2 | Totals are recomputed only when a source changes, never every tick. |
| C3 | Health and mana are our own numbers, independent of vanilla's 20 health points. |
| C4 | One damage formula per game, used for players and mobs, in one function. The game can replace the default. |
| C5 | Combat is decided by the server: reach, attack rate and targets are checked; nothing the client says is trusted. |
| C6 | Every kill has a killer (and assists), for loot, skills, quests and the ledger. |
| C7 | PvP happens only where a region allows it. |
| C8 | Stats are listed by the web API, and a snapshot of a player's stats is visible there if they allow it. |

## 3. Non-goals

| Not in this design | Who does it |
|---|---|
| What a mob is, its AI, its loot | [mobs](../mobs/README.md) |
| Abilities and their costs | [mechanics](../mechanics/README.md); they use mana and damage from here |
| Where on screen things are drawn | [HUD](../hud/README.md) |
| Death penalties of a game (coins lost, items kept) | each game, through `PlayerDeathEvent` handling of its own |
| Anti-cheat beyond the checks of §4.6 | later; hooks exist |

## 4. Design

### 4.1 Stats

A stat is an entry of the `stats` registry:

```java
public record Stat(
        Key key,              // pyrocube:strength
        Component name,       // "Strength"
        String symbol,        // "❁", drawn with the HUD font
        TextColor color,
        boolean percent,      // shown as 10% rather than 10
        double base,          // every player's value before any source
        double min, double max,
        StatGroup group       // COMBAT, GATHERING, MISC: for menus and the API
) implements Keyed {}
```

The stats the default formulas use are constants in `core:api` (`Stats.HEALTH`, `Stats.STRENGTH`,
...). They are a **default set**: a game registers the ones it uses, with its own bases, and adds its
own; a game without mana or critical hits does not register them, and the formulas treat a missing
stat as its base:

| Stat | Base | Used by |
|---|---|---|
| `pyrocube:health` | 100 | maximum health |
| `pyrocube:defense` | 0 | damage reduction (§4.5) |
| `pyrocube:strength` | 0 | melee and projectile damage |
| `pyrocube:damage` | 0 | weapon damage; only counts from the held weapon |
| `pyrocube:crit_chance` | 30 % | chance of a critical hit, capped at 100 % |
| `pyrocube:crit_damage` | 50 % | extra damage of a critical hit |
| `pyrocube:attack_speed` | 0 % | shortens the time between hits, capped at 100 % |
| `pyrocube:mana` | 100 | maximum mana, and ability damage scaling |
| `pyrocube:ability_damage` | 0 % | extra ability damage |
| `pyrocube:speed` | 100 | walking speed, 100 = vanilla, capped at 400 |
| `pyrocube:magic_find` | 0 | chance of rare drops ([mobs §4.6](../mobs/README.md#46-loot-tables)) |
| `pyrocube:mining_speed` | 0 | block breaking time ([blocks §4.3](../blocks/README.md#43-breaking)) |
| `pyrocube:mining_fortune`, `pyrocube:farming_fortune`, `pyrocube:foraging_fortune` | 0 | extra drops when gathering |

Games add their own stats as data or Java. A stat no formula uses is still shown, saved in snapshots
and published; it only does something once a system reads it.

### 4.2 Sources

A player's stats are the sum of **sources**. Each source gives a map of stat to value, and is
identified by a key, so it can be replaced when it changes:

| Source | Key | Changes when |
|---|---|---|
| base values | `base` | never |
| held weapon or tool | `hand` | held slot changes, the held stack changes |
| each armour piece | `armor/head`, ... | that slot changes |
| accessories | `accessories` | the accessory bag changes |
| skill levels | `skills` | a level up ([skills](../skills/README.md)) |
| temporary boosts | `boost/<id>` | added with a duration, removed when it ends |
| anything else a system adds | its own key | that system says so |

```java
StatSheet sheet = Stats.of(player);
sheet.set("boost/pyrocube:berserk", Map.of(Stats.STRENGTH, 50.0), Duration.ofSeconds(10));
double strength = sheet.get(Stats.STRENGTH);
```

* **Item sources use `ItemStats.of(stack)`** ([items §8](../items/README.md#8-stats)), the same
  function the lore uses, so the lore is always right.
* Which category counts in which slot is decided here: weapons and tools in the main hand, armour in
  their slot, accessories in the accessory bag. A sword worn on the head (by a command) gives nothing.
* **Equipment changes** are detected by one shared watcher (`EquipmentWatcher`): held slot changes,
  and changes to the main hand, armour and accessory containers. The mechanics system uses the same
  watcher for passive abilities ([mechanics §4.8](../mechanics/README.md#48-passive-and-set-abilities)).

**Totals:** `total = clamp((Σ flat values) × (1 + Σ percent bonuses ÷ 100), min, max)`. A source can
give flat values (`+40 strength`) and percent bonuses (`+10 % strength`). Totals are cached and
recomputed only when a source changes (C2), and a `StatsChangeEvent` tells interested systems (HUD,
speed).

**Speed** is applied by setting the player's `MOVEMENT_SPEED` attribute to `0.1 × speed ÷ 100` when
the total changes.

### 4.3 Health

* **Maximum health** is the `health` stat. **Current health** is a number in memory, full when the
  player joins; it is not saved.
* **The vanilla hearts are a display.** The player's vanilla `MAX_HEALTH` attribute stays at 20, and
  their vanilla health is set to `20 × current ÷ maximum`, rounded up while alive, so the hearts show
  the proportion. The real number is on the action bar.
* **Regeneration:** every second, `1 % of maximum + health regen stat`, outside combat (no damage
  taken for 5 seconds), and half of it in combat. The rates are settings of the game; these are the
  defaults.
* **Death:** when current health reaches 0, the combat system fires `PyroDeathEvent` (with the killer
  if any), the game decides what is lost, and the player respawns at the game's respawn point with
  full health and mana. Minestom's own death screen is not used.

### 4.4 Mana

* **Maximum mana** is the `mana` stat. Current mana is in memory, full at join, not saved.
* **Regeneration:** 2 % of maximum every second.
* `Mana.has(player, n)` and `Mana.take(player, n)` are what the mechanics pipeline uses for costs
  ([mechanics §4.7](../mechanics/README.md#47-costs)).

### 4.5 Damage

One function computes every hit (C4). It is a `DamageFormula` that a game can replace in
`onInitialize`; the default is:

```
melee / projectile:
    raw = (5 + damage) × (1 + strength ÷ 100)
    critical (random < crit_chance):  raw × (1 + crit_damage ÷ 100)
    × (1 + Σ additive bonuses ÷ 100)      enchantments, abilities ("+20 % against spiders")
    × Π multipliers                         rare effects ("× 2 on the first hit")

ability:
    raw = base × (1 + mana ÷ 100 × scaling) × (1 + ability_damage ÷ 100)
    (base and scaling are parameters of the mechanic)

taken = raw × 100 ÷ (100 + defense)        not for TRUE damage
```

* `damage` is the held weapon's stat; armour or accessories with `damage` give nothing.
* **Defense** reduces damage with diminishing returns: 100 defense halves it, 300 quarters it, and no
  amount makes a player immune.
* **Damage types:** `MELEE`, `PROJECTILE`, `ABILITY`, `TRUE` (ignores defense), `FALL`, `FIRE`,
  `VOID`. Environment damage (fall, fire, void) is a share of maximum health, so it stays meaningful
  at any level.
* **Mobs use the same function**, with the mob's stats ([mobs §4.2](../mobs/README.md#42-mob-definitions)).

### 4.6 The combat flow

```
EntityAttackEvent (a player hits an entity)
  1. checks: same instance, target alive and attackable, within reach (3 blocks + margin),
     not faster than attack_speed allows, PvP allowed if the target is a player (regions)
       └─ fails: nothing happens (and anti-cheat is told)
  2. damage = the formula of §4.5
  3. CombatDamageEvent (cancellable, damage can be changed): enchantments, abilities, game rules
  4. apply: target's health -= damage; contribution recorded (§4.7); knockback; damage indicator
  5. the attacker's hit abilities run (mechanics, trigger "hit")
  6. target dies: CombatKillEvent (killer, assists, damage type) ──► loot, skills, coins, quests
```

* **Attack rate:** the time between two hits is `10 ticks × (1 − attack_speed ÷ 100 × 0.5)`, at
  least 5 ticks. Faster hits are ignored. The client's attack-cooldown indicator is hidden by setting
  the player's vanilla `ATTACK_SPEED` attribute high, since the server decides.
* **Reach** is checked with the server's positions of both entities and their bounding boxes, with a
  small margin for latency.
* **Projectiles** (bows, abilities) carry their shooter and their damage, computed when shot, and go
  through steps 3 to 6 when they hit.
* **Knockback** is vanilla-like, reduced by a knockback resistance stat if a game adds one.

### 4.7 Kills and assists

Every damageable entity keeps, while alive, who damaged it: player, total damage, last hit time. When
it dies:

* the **killer** is the player who dealt the last damage within the last 10 seconds (or the last
  player to damage it at all, for damage over time);
* **assists** are the other players who dealt at least 10 % of its maximum health in the last 30
  seconds.

`CombatKillEvent` carries both, and how the entity was spawned (natural or not, from mobs), for
quests and anti-farming.

### 4.8 Display

| Where | What | Through |
|---|---|---|
| Action bar | current / maximum health, defense, current / maximum mana | [HUD §4.2](../hud/README.md#42-action-bar) |
| Hearts | the proportion of health (§4.3) | vanilla |
| Damage indicators | the damage of each hit, floating where it landed, for one second; criticals styled differently | `TextDisplay` entities, visible only to players near, pooled |
| Stats menu | every stat with its total and its sources | [menus](../menus/README.md), from the profile menu |

### 4.9 Saved and public data

* Stats are not saved: they are computed from what is saved (items, skills).
* At every save, a **snapshot** of the player's totals is written to the member section
  `pyrocube:stats` (API category `stats`), so the web API and tools can show them without
  recomputing.
* The `stats` registry is published, so tools know every stat's name, symbol and format.

### 4.10 Threads

Everything runs on the tick thread of the player's instance (or the mob's). Stat sheets are changed
only there.

### 4.11 Elements and resistances

Besides the damage types of §4.5, a hit can carry an **element**: `fire`, `ice`, `poison`, `holy`,
`shadow`. Elements make gear choices matter against different enemies.

* Weapons and abilities declare their element (`"element": "pyrocube:fire"`); most physical hits have
  none.
* Each element has a resistance stat (`pyrocube:fire_resistance`, in percent, capped at 75). After
  defense, `taken × (1 − resistance ÷ 100)`.
* Mobs declare weaknesses as negative resistances (`fire_resistance: -50` for an ice golem: +50 %
  fire damage taken), shown in their bestiary entry ([skills §4.10](../skills/README.md#410-bestiary)).
* Elements are entries of an `elements` registry, with a colour and an icon, so damage indicators show
  them.

### 4.12 Shields and healing

* **Shields** (absorption) are a pool of temporary health that takes damage before health, from
  abilities and effects ([mechanics §4.15](../mechanics/README.md#415-status-effects)). Each shield has a
  source, an amount and a duration; several shields stack up to 50 % of maximum health. Shields show
  as extra hearts (vanilla absorption) and in the action bar.
* **Healing** goes through one function, `Combat.heal(target, amount, source)`, scaled by the target's
  `pyrocube:healing_received` (percent) and the healer's `pyrocube:healing_power`. Healing others
  counts for assists (§4.7). An effect can block healing (`pyrocube:grievous`).

### 4.13 On-hit stats

| Stat | Effect |
|---|---|
| `pyrocube:ferocity` | each 100 ferocity gives one extra strike of the same hit (a remainder gives the chance of one more), shown as a slash effect; extra strikes do not trigger `hit` abilities again |
| `pyrocube:lifesteal` | heals the attacker by a percent of the damage dealt, capped per second |
| `pyrocube:armor_penetration` | ignores a percent of the target's defense |
| `pyrocube:attack_speed` | shortens the attack cooldown (attribute `ATTACK_SPEED`), capped at +100 % |

On-hit stats apply to melee and projectiles, not to abilities, unless an ability says so.

### 4.14 Persistent buffs

Some buffs last hours or days in **real time**, across servers and logouts: a booster bought in a
shop, a god potion, a guild perk.

* A member section `pyrocube:buffs` holds `[{ id, level, until: <epoch ms>, source }]`.
* At join, and when one is added, each active buff becomes the stat source `buff/<id>`; a timer
  removes it at `until`. Expired entries are dropped at the next save.
* Real time means the buff runs out while the player is offline. Buffs that should only count while
  playing (rare) store the remaining duration instead and pause on logout.
* Buffs can also give non-stat perks (more XP, magic find, keeping coins on death); systems ask
  `Buffs.has(player, id)`.
* The HUD shows active buffs in a sidebar line with the shortest time left, and a menu lists all of
  them.

### 4.15 Combat state and regeneration

* A player is **in combat** for 5 seconds after dealing or taking combat damage.
* Out of combat, health regenerates at `1.5 % of max health + health_regen` per second; in combat, a
  third of that. Mana regeneration is not affected.
* Some actions are refused in combat: wardrobe swaps
  ([items §24](../items/README.md#24-wardrobe)), opening storage, warping, changing profile.
* **Combat logging** in PvP regions: leaving while in combat with a player leaves a copy of the player
  (a mob with their equipment and health) for 10 seconds; if it is killed, the player dies at their
  next join with the death rules of the region ([regions §4.12](../regions/README.md#412-death-rules)).
  Outside PvP regions, nothing happens.

### 4.16 PvP balance

Stats are tuned against mobs, where numbers grow large; between players they would one-shot. In
regions with PvP:

* damage between players is multiplied by `pvp.damage` (0.25 by default, per region);
* critical damage between players is capped at +150 %;
* defense counts with a floor of 25 % damage taken, so stacking defense cannot make a player immune;
* shields and healing from abilities are halved.

The factors are settings of the region, so an arena can use "pure" numbers and an open-world PvP zone
softer ones.

### 4.17 Combat log

Players and staff can see how damage was computed:

* `/combatlog` shows the last 20 hits dealt and received: the attacker, the type and element, the raw
  value, each factor applied (strength, crit, bonuses, defense, resistance), and the result.
* Hits are kept in a ring buffer in memory, per player, for 5 minutes.
* The same records feed anti-cheat signals ([moderation §4.11](../moderation/README.md#411-anti-cheat-signals)):
  hits from too far, too fast or through walls.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Stat`, `Stats`, `StatSheet`, `Mana`, `Health`, `EquipmentWatcher` | `core:api` | `net.pyrocube.core.api.combat` |
| The damage formula, the combat flow, kills, indicators, the events | `core:api` | `net.pyrocube.core.api.combat` |
| Stats of a game | the game's module | `content/stats.json` or Java |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Vanilla attributes for every stat** | Vanilla has no crit chance, mana or fortune, and its attribute maths and display do not match ours. Attributes are used only to apply results (speed, attack cooldown display). |
| **Recomputing stats every tick** | Simple but wasteful: stats change a few times a minute (C2). |
| **Vanilla health as the real health** | 20 points cannot represent thousands of health with small hits. |
| **A separate formula for mobs** | Two formulas drift apart; balancing would mean changing both. |
| **Saving current health and mana** | Players would join half dead after switching server. Full at join is simple and expected. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Is PvP part of any game? | no game; regions allow it where a game wants it |
| Q2 | Are cooldown and cost reductions stats? | yes, `pyrocube:cooldown_reduction` and `pyrocube:mana_cost_reduction` when the first item needs one |
| Q3 | Do accessories stack if a player has two of the same? | no: only the best of a family counts, decided by the accessory bag design when it exists |

## 8. Testing plan

* Totals: base + sources + percent bonuses give the expected value, clamped; removing a source
  restores the previous total; a timed boost ends on time.
* Equipment: holding a sword changes `damage`, wearing it on the head does not; one change triggers
  one recomputation.
* Formula: reference cases (no crit, crit, defense 0, 100, 300, true damage) give the expected numbers;
  players and mobs give the same result for the same stats.
* Combat checks: a hit beyond reach, faster than the attack rate, or on a player outside PvP regions
  does nothing.
* Kills: killer and assists as defined, with time windows.
* Hearts: health 450 of 1000 shows 9 of 20; never 0 while alive.
* Snapshot: the stats section after a save holds the totals.
