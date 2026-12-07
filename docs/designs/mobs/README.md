# Mobs, spawning and loot tables

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md) (`entities`,
`loot_tables`), [Stats and combat](../stats/README.md), [Mechanics](../mechanics/README.md) (mob
abilities), [Regions](../regions/README.md) (spawn zones), the worlds api (`EntityCodec`). **Used
by:** [quests](../quests/README.md) (kills), [skills](../skills/README.md) (XP, collections),
[economy](../economy/README.md) (coin drops), [blocks](../blocks/README.md) and fishing (loot
tables). **Code:** `core:api`, packages `net.pyrocube.core.api.mob` and `net.pyrocube.core.api.loot`
(not written yet).

## 1. Purpose

Combat content needs enemies: mobs with levels, stats and names over their heads, that spawn in the
right places at the right density, fight with abilities, and drop loot that sometimes is rare and
announced. Loot tables are also used by blocks, fishing and chests. This design defines mob
definitions, their AI, spawning, bosses, and loot tables.

## 2. Requirements

| # | Requirement |
|---|---|
| O1 | Mobs are content: definitions in data files, checked at start, published for the web API. |
| O2 | Mobs use the same stats and damage formula as players. |
| O3 | Spawning keeps a target density near players and costs nothing where nobody is. |
| O4 | Loot is rolled by the server, personal to the killer, and rare drops are never lost. |
| O5 | The magic find stat makes rare drops more likely, in one formula. |
| O6 | Spawned mobs are not saved; persistent creatures (pets, NPC-like mobs) are, through PUMP. |

## 3. Non-goals

* **NPCs** (talking, shops): [NPCs](../npcs/README.md).
* **Full animation tooling** (an editor for models and keyframes). Custom models (§4.14) are written
  as content files.

## 4. Design

### 4.1 Mobs are entities

Mobs are entries of the `entities` registry ([registry §4.3](../registry/README.md#43-the-registries-of-the-network)),
implemented with Minestom's `EntityCreature`.

### 4.2 Mob definitions

```json
{
  "id": "pyrocube:cave_spider",
  "name": {"text": "Cave Spider"},
  "type": "minecraft:cave_spider",
  "level": 12,
  "stats": { "pyrocube:health": 500, "pyrocube:damage": 40, "pyrocube:defense": 20, "pyrocube:speed": 110 },
  "ai": { "preset": "melee", "follow_range": 16 },
  "abilities": [ { "trigger": "hit", "mechanic": "pyrocube:effect",
                   "params": { "effect": "minecraft:poison", "duration": 60, "amplifier": 0, "on": "target" },
                   "chance": 0.2 } ],
  "loot": "pyrocube:mobs/cave_spider",
  "money": 8,
  "skill_xp": { "pyrocube:combat": 12 },
  "equipment": { "main_hand": null },
  "persistent": false
}
```

* `stats` feed the combat formula (O2, [stats §4.5](../stats/README.md#45-damage)).
* `money` is an amount of the game's main currency, or a bundle naming currencies
  ([economy §4.21](../economy/README.md#421-costs-and-payments)). A virtual currency goes to the killer's purse; a
  physical one drops as coins where the mob died, protected for the killer like loot
  ([economy §4.20](../economy/README.md#420-physical-currencies)). `skill_xp` goes to their skills; `loot` is
  rolled for the killer (§4.6).
* **Nameplate:** the custom name shows `Lv12 Cave Spider 450/500❤` (the format is a setting of the
  game), updated when health changes, at most twice a second.

### 4.3 AI

Presets map to Minestom goals (`MeleeAttackGoal`, `RangedAttackGoal`, `RandomStrollGoal`,
`FollowTargetGoal`, `RandomLookAroundGoal`) and our own:

| Preset | Behaviour |
|---|---|
| `melee` | wanders; targets the closest player in range; chases and hits |
| `ranged` | keeps its distance and shoots |
| `passive` | wanders; flees when hit |
| `stationary` | does not move; attacks in range (turrets, some bosses) |
| `boss` | a scripted sequence of phases, each with its abilities (§4.5) |

* Mobs leash to their spawn zone: if pulled more than `leash` blocks away, they return and heal.
* **Mob abilities** are mechanics with the mob as caster. This needs the mechanics context to accept
  any living entity as caster, not only players (answering [mechanics §9](../mechanics/README.md#9-open-questions)
  Q2): costs and cooldowns for mobs are per mob, without mana.

### 4.4 Spawning

Spawn zones are regions with a spawn table:

```json
{
  "region": "pyrocube:spider_caves",
  "entries": [ { "mob": "pyrocube:cave_spider", "weight": 8 }, { "mob": "pyrocube:broodmother_spawn", "weight": 1 } ],
  "max_alive": 25,
  "interval": 40,
  "conditions": { "light_max": 7, "y": [20, 60] }
}
```

* Every `interval` ticks, a zone with players inside or within 32 blocks, and fewer than `max_alive`
  mobs, spawns one at a random valid position (solid ground, two air blocks, conditions met) at least
  8 blocks from every player (O3).
* Mobs with no player within 64 blocks for 60 seconds despawn.
* A zone with no players does nothing.
* Mobs spawned by zones are marked `natural`; mobs summoned by players are not (quests and skills
  can tell, [quests §12](../quests/README.md#12-integrity)).

### 4.5 Bosses

* A boss is a mob with `preset: boss`, phases (health thresholds that change its abilities and
  stats), a boss bar for nearby players ([HUD §4.5](../hud/README.md#45-boss-bars-and-titles)), and a
  summon (an item used at an altar, a timer, an event).
* **Loot for every participant:** every player who dealt at least a minimum share of damage rolls the
  boss's loot for themselves, with a bonus for the top damage dealers.

### 4.6 Loot tables

Loot tables are entries of the `loot_tables` registry, used by mobs, blocks, fishing and chests:

```json
{
  "id": "pyrocube:mobs/cave_spider",
  "rolls": 1,
  "entries": [
    { "item": "pyrocube:spider_fang", "count": [1, 2], "weight": 90 },
    { "nothing": true, "weight": 10 }
  ],
  "always": [ { "item": "minecraft:string", "count": [1, 3] } ],
  "rare": [ { "item": "pyrocube:venom_charm", "chance": 0.002, "announce": true } ]
}
```

* `entries` are weighted, rolled `rolls` times; `always` are given every time; `rare` are rolled
  independently by chance.
* **Magic find** (O5): a rare entry's chance is `chance × (1 + magic_find ÷ 100)`, never above 1. Only
  rare entries are affected.
* **Fortune** for blocks: each fortune stat gives a chance of extra counts on `always` and `entries`.
* **Delivery** (O4): drops go to the killer's inventory; if it is full, they are dropped as item
  entities visible only to the killer, which only they can pick up. **Rare drops** go to the inventory
  or the mailbox ([economy §4.7](../economy/README.md#47-mailbox)), never to the ground, and are
  announced to the player ("RARE DROP! Venom Charm (+120 % magic find)").
* Unique items dropped are created with `Items.create` and logged in the ledger as created, with the
  loot table as the source.

### 4.7 Persistent creatures

Mobs that must stay (an island's pet, a tamed creature) set `persistent: true`: their kind has an
`EntityCodec` that saves what is specific to them, and PUMP keeps them with the chunk (O6,
[CUSTOM_CONTENT.md](../../pump/CUSTOM_CONTENT.md#2-custom-entities)). Spawned mobs are never saved.

### 4.8 Limits

At most 200 mobs per instance and the zone's `max_alive`; AI ticks only for mobs within 48 blocks of a
player, others stand still until a player comes near.

### 4.9 Elite mobs

A small chance turns a spawned mob into an **elite** with one or two **affixes**:

```json
{ "id": "pyrocube:affix/vampiric", "name": {"text": "Vampiric", "color": "dark_red"},
  "stats": { "pyrocube:health": "+50%" }, "abilities": [ { "trigger": "hit", "mechanic": "pyrocube:heal", "params": { "percent_of_damage": 30, "targets": "self" } } ] }
```

* Affixes are entries of an `affixes` registry: stat multipliers and abilities. Examples: swift
  (+50 % speed), armored (+100 % defense), vampiric, explosive (explodes on death), splitting (splits
  into two smaller copies).
* The spawn table sets the elite chance per zone (2 % by default); the name shows the affixes
  ("Vampiric Swift Cave Spider") and the mob glows.
* Elites drop more: their loot table is rolled twice, and rare entries get a bonus chance.
* Some affixes are forbidden together (two that both change size), checked at start.

### 4.10 Hunts

Players can start a personal **hunt** against a mob family, a progression of its own:

* `/hunt` (or an NPC) starts a hunt of a tier for coins: "Kill spiders worth 1500 hunt XP". Each kill
  of the family gives hunt XP by mob level.
* At the target, a **hunt boss** spawns next to the player, **visible only to the player and their
  party**. It is a boss (§4.5) with a time limit: failing to kill it in 3 minutes fails the hunt.
* Killing it gives its loot table and **hunt levels** for that family (a member section
  `pyrocube:hunts`), which give stats and unlock higher tiers and recipes.
* Only one active hunt at a time; it is saved in the section, so it survives a server change
  (the boss does not: an unspawned boss spawns again when the player is in a valid zone).

### 4.11 Threat and party scaling

For bosses, the target is not simply the closest player:

* Each boss keeps a **threat table**: damage dealt adds threat, healing allies adds half, taunt
  abilities add a lot. The boss targets the highest threat, switching only when another player's
  threat is 10 % above, so the target does not flicker.
* **Scaling:** a boss's health grows with the number of players who joined the fight:
  `health × (1 + 0.6 × (players − 1))`. Damage does not scale, so groups are rewarded but not
  required.
* Participation (§4.5) uses the threat table: players with at least 5 % of total threat get loot.

### 4.12 World events

Scheduled events in a region, for everyone on the instance:

* A **world event** has a schedule (every 2 hours, or when a feature flag turns on), a region, and
  phases: waves of mobs from a spawn table, then a boss.
* Players are told 5 minutes before by announcement and countdown ([HUD §4.10](../hud/README.md#410-countdowns)),
  and the event's progress shows on a boss bar while they are in its region.
* A temporary region locks the event area's flags (no movement abilities out, no entry after the
  boss starts) ([regions §4.11](../regions/README.md#411-temporary-and-scheduled-regions)).
* Rewards by contribution (damage, kills, healing), given at the end to every participant, by mail
  if their inventory is full. Network events announce it to the game
  ([messaging §4.9](../messaging/README.md#49-network-events)).

### 4.13 Pets

**Pets** follow the player, give stats and level up:

* A pet is an **item** of category `pet`, with `pet: { type, rarity, level, xp, held_item }` in its
  `custom_data`. Pets are unique items (uuid, ledger, tradeable).
* Pets live in the **pet menu**, a member section `pyrocube:pets` holding the pet items, and one can
  be **active**. The active pet gives stats and abilities by type, rarity and level (definitions in a
  `pets` registry), as the stat source `pet`.
* The active pet appears as a small follower entity (an `ItemDisplay` or a mob type with a custom
  model) that floats near the player. It is visual only: it has no AI goals beyond following, cannot be
  hit, and is not saved.
* Pets gain XP from a share of the player's skill XP ([skills §4.9](../skills/README.md#49-xp-boosts)),
  more for their own skill type, up to level 100. The level is written into the pet item at save time
  (and when it leaves the menu), not on every XP gain.
* A **pet item** (`held_item`) adds a small bonus, swapped in the pet menu.

### 4.14 Custom models

Mobs can use custom models instead of a vanilla look:

* A model is a set of **parts**, each an `ItemDisplay` with a custom model from the pack, riding an
  invisible base entity that has the hitbox, AI and nameplate.
* **Animations** (idle, walk, attack, death) are keyframes in content: per part, a position, rotation
  and scale over time. The server sends display transformation updates with interpolation, so the
  client animates smoothly between keyframes.
* Budget: at most 8 parts per model, animations sent only to players within 48 blocks, and a total of
  200 animated parts per instance. Bosses use models; common mobs stay vanilla types.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| Mob definitions, AI presets, spawning, bosses, nameplates | `core:api` | `net.pyrocube.core.api.mob` |
| Loot tables, rolling, delivery | `core:api` | `net.pyrocube.core.api.loot` |
| Mobs, spawn zones and loot tables of a game | the game's module | `content/mobs/`, `content/spawns/`, `content/loot/` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Vanilla spawning rules** | Minestom has none, and the games place mobs by area, not by biome and light only. A game that wants vanilla-like spawning defines zones that cover its world. |
| **Shared drops on the ground** | Players steal each other's drops, and items on the ground are lost on unload. |
| **Saving every mob** | Thousands of transient entities written with chunks for nothing; zones respawn them. |
| **A separate formula for magic find per table** | One formula is understandable and testable. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Do assists get loot from normal mobs? | no, only from bosses |
| Q2 | Are rare drops announced to the instance or only to the player? | only to the player, except "legendary" announcements to the instance |

## 8. Testing plan

* A zone keeps `max_alive` mobs near players and spawns nothing without players.
* Mob damage to a player matches the formula with the mob's stats.
* Loot: weights over many rolls match within tolerance; magic find raises rare chances as specified;
  rare drops with a full inventory go to the mailbox.
* Personal drops cannot be picked up by others.
* A persistent creature survives a chunk unload; a spawned mob does not.
