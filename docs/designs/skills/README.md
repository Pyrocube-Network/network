# Skills and collections

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md),
[Storage](../storage/README.md), [Stats](../stats/README.md) (skill stat rewards),
[Blocks](../blocks/README.md) and [Mobs](../mobs/README.md) (where XP and collected items come
from), [Servers](../servers/README.md) (leaderboard job). **Used by:** [quests](../quests/README.md)
(conditions and rewards), [recipes](../recipes/README.md) (unlocks). **Code:** `core:api`, package
`net.pyrocube.core.api.skill` (not written yet). Skills and collections of a game are content in its
module.

## 1. Purpose

In many games, long-term progression comes from doing things: mining raises a mining skill, whose
levels give stats and rewards; gathering a material fills its collection, whose tiers unlock recipes.
Which skills and collections exist, and every number in them, are content of each game; a game that
wants neither registers none. This design defines **skills** (XP, levels, rewards, where XP comes from), **collections**
(counts, tiers, unlocks), how they are saved and shown, and **leaderboards**.

## 2. Requirements

| # | Requirement |
|---|---|
| K1 | Skills, their XP curve and rewards are content, per game. |
| K2 | XP comes only from server-side actions (breaking, killing, fishing), not from trades or commands. |
| K3 | Collections count items obtained by gathering, not by trading, so they cannot be bought. |
| K4 | Level and tier rewards are applied once, and again consistently if the content changes. |
| K5 | Rankings (top players by skill) are available in game and in the web API, without heavy queries on every view. |

## 3. Non-goals

* **Classes** (a different progression model, wanted by Project Beta): a later design, which can
  reuse skills' XP curves.
* **Pets** that boost skills: later.

## 4. Design

### 4.1 Skills

```json
{
  "id": "pyrocube:mining",
  "name": {"text": "Mining"},
  "icon": "minecraft:stone_pickaxe",
  "max_level": 50,
  "xp": [50, 125, 200, 300, 500, 750, 1000, 1500, 2000, 3500],
  "xp_curve": { "after": 10, "multiply": 1.25 },
  "rewards": [
    { "every": 1, "stats": { "pyrocube:mining_fortune": 4 } },
    { "level": 5, "money": 5000 },
    { "level": 10, "unlock": "pyrocube:recipe/compact_cobblestone" }
  ]
}
```

* `xp` lists the XP needed for each level; after it, `xp_curve` multiplies the last value per level.
* **Rewards** per level or every N levels: stats (applied as the `skills` stat source,
  [stats §4.2](../stats/README.md#42-sources)), money and items (a bundle,
  [economy §4.21](../economy/README.md#421-costs-and-payments), through the mailbox if it does not fit), unlocks
  (§4.4).
* Stat rewards are **recomputed from the level**, not stored: `level 23 × 4 mining fortune`, so
  changing the content changes every player's bonus at their next join (K4). One-time rewards (coins,
  items) are given when the level is reached and remembered in the section (§4.6), so they are given
  once.

### 4.2 XP sources

XP is given by the systems where actions happen (K2), through one call:

```java
Skills.addXp(player, Skills.MINING, 12.5, XpSource.BLOCK);
```

| Source | Where the amount comes from |
|---|---|
| breaking a block | the block's entry in `content/skill_xp.json` (`minecraft:stone: { mining: 1 }`) or a custom block's definition ([blocks](../blocks/README.md)) |
| killing a mob | the mob definition's `skill_xp` ([mobs §4.2](../mobs/README.md#42-mob-definitions)) |
| fishing, farming, crafting | their systems, with amounts in content |

* A stat per skill can boost XP (`pyrocube:mining_wisdom`: +1 % per point).
* Blocks placed by players give no XP when broken (a block entity flag set when placed), so
  place-and-break loops are useless.

### 4.3 Level up

When XP crosses a level: the level's rewards are given, the stats are recomputed, a title and a sound
play (through the HUD's queue), `SkillLevelUpEvent` fires, and quests recheck their conditions
([quests §8.3](../quests/README.md#83-starting)).

### 4.4 Unlocks

An **unlock** is a key (`pyrocube:recipe/compact_cobblestone`, `pyrocube:area/deep_caves`) remembered
for the member in the section `pyrocube:unlocks` (a set). Skills, collections and quest rewards add
unlocks; recipes, regions and NPCs check them. One mechanism for every "you can now ...".

### 4.5 Collections

```json
{
  "id": "pyrocube:cobblestone",
  "items": ["minecraft:cobblestone"],
  "category": "mining",
  "tiers": [
    { "amount": 50,   "unlock": "pyrocube:recipe/cobblestone_generator" },
    { "amount": 1000, "unlock": "pyrocube:recipe/compact_cobblestone" },
    { "amount": 25000, "money": 10000 }
  ]
}
```

* A collection counts the items it lists when they are **gathered**: dropped by a block the player
  broke or a mob they killed, or caught by fishing. The gathering systems call
  `Collections.add(player, itemId, count)` at that moment (K3). Picking up an item someone else
  dropped, buying it or trading it does not count.
* Reaching a tier gives its rewards once, remembered in the section.
* **Co-op:** each member has their own counts; the collections menu shows the profile's total (read
  from the other members' saved documents when the menu opens). Whether tiers unlock from the
  profile total is open (§7).

### 4.6 Saved data

Member section `pyrocube:skills` (API category `skills`):

```
{ skills: { "pyrocube:mining": { xp: 125000.5, rewarded: 23 } },
  collections: { "pyrocube:cobblestone": { count: 1840, rewarded: 2 } } }
```

`rewarded` is the last level or tier whose one-time rewards were given. Levels are computed from XP
and the content, never stored, so a changed curve applies at once.

Member section `pyrocube:unlocks` (API category `skills`): a sorted list of keys.

### 4.7 Leaderboards

* A job ([servers §4.6](../servers/README.md#46-background-jobs)) recomputes, every 10 minutes, the
  top 100 members of each game for each skill and for total skill XP, with an aggregation on `members`,
  and writes them to `leaderboards`: `{ _id: "alpha/pyrocube:mining", entries: [{ player,
  profile, value }], at }`.
* Menus and the web API read `leaderboards` (K5); nobody queries `members` for a ranking on demand.
* Skills add the hologram list type `pyrocube:leaderboard` (parameter `board`, shared, refreshed
  every minute) and the placeholders `{skill:<skill>}` and `{leaderboard_rank:<board>}`
  ([placeholders §4.8](../placeholders/README.md#48-the-first-placeholders)), so a game puts a paginated
  leaderboard on a wall with a content file ([holograms §4.6](../holograms/README.md#46-lists-and-pages)).
* Players who hide the `skills` category from the API are left out of public leaderboards, and shown
  only to themselves in game.

### 4.8 Perk trees

Levels give stats automatically; **perk trees** give choices.

```json
{ "skill": "pyrocube:mining", "perks": [
  { "id": "pyrocube:mining/efficient", "name": {"text": "Efficient"}, "max": 5, "cost": 1,
    "stats": { "pyrocube:mining_speed": 20 }, "requires": [] },
  { "id": "pyrocube:mining/prospector", "max": 1, "cost": 3, "requires": ["pyrocube:mining/efficient:3"],
    "abilities": [ { "trigger": "break", "mechanic": "pyrocube:extra_drop", "chance": 0.05 } ] } ] }
```

* Each skill level gives 1 perk point **for that skill's tree**. Points are computed from the level,
  spent points are saved (`perks: { "pyrocube:mining/efficient": 3 }` in the skills section).
* A perk has ranks, a cost per rank, requirements (other perks at a rank) and gives stats (source
  `perks`) and passive abilities.
* **Respec:** resetting a tree costs coins, growing with each respec, and refunds every point.
* A content change that makes saved spending invalid (a perk removed, costs raised) refunds that
  tree's points at the next join and tells the player.

### 4.9 XP boosts

Every XP gain goes through one formula:

```
xp = base × (1 + wisdom ÷ 100) × (1 + Σ boosts ÷ 100)
```

| Boost | Source |
|---|---|
| personal | persistent buffs from consumables ([stats §4.14](../stats/README.md#414-persistent-buffs)) |
| network events | a feature flag such as `boost:double_xp` with a percent ([registry §4.12](../registry/README.md#412-feature-flags)) |
| party | +5 % per other party member within 30 blocks, up to +20 % |
| guild | a perk of guild levels ([social §4.6](../social/README.md#46-guilds)) |

* Boosts add, never multiply each other, so stacking every boost stays predictable.
* A share of the final XP (10 %) also goes to the player's guild and active pet
  ([mobs §4.13](../mobs/README.md#413-pets)), without reducing the player's own XP.

### 4.10 Bestiary

The bestiary counts kills per **mob family** (`pyrocube:spiders` includes cave spiders, broodmothers
and their elite variants):

* Each family has tiers by kills (10, 50, 250, 1000...). Each tier gives small permanent stats against
  that family ("+2 % damage to spiders") and a little magic find. The first kill reveals the family's
  page: health, damage, weaknesses ([stats §4.11](../stats/README.md#411-elements-and-resistances)),
  where it spawns, its loot table with chances.
* Counts live in the skills section (`bestiary: { "pyrocube:spiders": 312 }`), updated by the kill event.
  Only kills of `natural` mobs count ([mobs §4.4](../mobs/README.md#44-spawning)).
* Families are tags of the `entities` registry ([registry §4.10](../registry/README.md#410-tags)).

### 4.11 Profile level

One number summarises a profile's progress: the **profile level**, shown in the name tag and the tab
list ([HUD §4.7](../hud/README.md#47-name-tags)).

* Profile XP comes from many systems, each with a table in content: skill levels (5 XP each),
  collection tiers (4), bestiary tiers (2), quests completed (by quest), runs completed, unique
  accessories, island value milestones.
* It is **computed** from the saved state at join and updated when one of those changes, never stored
  as the truth, so changing the table re-levels everyone consistently.
* Content can require a profile level (an area, an NPC, a run), which gives players a clear "what
  next".
* Level 100 milestones give cosmetic rewards (a name colour) through unlocks.

### 4.12 Level caps

Some skills do not reach their maximum at once: the cap starts lower and is raised by progression.

* `"max_level": 60, "initial_cap": 50`, and quest rewards of type `pyrocube:raise_cap` raise the
  member's cap by steps.
* XP above the cap is still recorded (as overflow), so raising the cap gives the levels already earned
  at once. Nothing earned is lost to the cap.

### 4.13 Weekly leaderboards

All-time leaderboards favour old players. Besides them ([§4.7](#47-leaderboards)):

* **Weekly boards** rank the XP gained since Monday 00:00 UTC. The leaderboard job keeps a snapshot
  of each member's XP at the week start (in `leaderboard_snapshots`), and ranks the difference.
* At the end of the week, the top 100 get rewards by mail (cosmetics, titles), and the final board is
  kept in `leaderboards` as `…/week/2026-W49`.
* A **friends** view ranks the player among their friends, computed on demand from their friends'
  saved data (at most 200 reads, cached for 10 minutes).

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Skill`, `Collection`, `Skills`, `Collections`, `Unlocks`, menus, events | `core:api` | `net.pyrocube.core.api.skill` |
| Leaderboard job | `core:internal` | `net.pyrocube.core.internal.skill` |
| Skills, collections, XP tables of a game | the game's module | `content/skills/`, `content/collections/`, `content/skill_xp.json` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Storing levels** | A changed curve would leave saved levels wrong. XP is the truth; levels are computed. |
| **Counting collections at pickup** | Traded and bought items would count (K3). |
| **Live leaderboard queries** | An aggregation over every member per view. A job every 10 minutes is enough for rankings. |
| **Stat rewards stored as given** | Content changes would not reach players. Computed from level, they always match. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | In profiles with several members, do collections unlock tiers from the profile total? | no, per member, with the total shown |
| Q2 | Which skills and collections each game has | decided in each game's design |

## 8. Testing plan

* XP across several levels gives every level's rewards once; stat rewards follow the level after a
  content change.
* Breaking a player-placed block gives no XP and no collection count.
* A traded item does not count for collections; a gathered one does.
* Unlocks added by skills, collections and quests are seen by recipes.
* The leaderboard job writes the top entries and leaves out hidden players.
