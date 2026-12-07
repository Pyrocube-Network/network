# Quests and advancements

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md),
[Storage](../storage/README.md) (progress), [Custom items](../items/README.md) (rewards, item
objectives), [Mechanics](../mechanics/README.md) (ability objectives). [NPCs](../npcs/README.md)
(talk and deliver objectives), [menus](../menus/README.md) (the quest log),
[skills](../skills/README.md) (conditions and rewards). **Code:** `core:api`, package
`net.pyrocube.core.api.quest` (not written yet). Quest content goes in each game's module, as data
files.

## 1. Purpose

Players need goals and a record of what they have done:

* **Quests** are goals a player takes on: talk to an NPC, kill ten cave spiders, bring back an item,
  get a reward. They can have several stages, prerequisites, time limits, and can repeat every day or
  week.
* **Advancements** are milestones reached by playing, without accepting anything: "first island
  upgrade", "reach mining level 10". They are shown in the vanilla advancement screen.

Both are the same thing underneath: conditions to start, objectives that progress from what the player
does, and something that happens at the end. This design builds **one engine** for both: how they are
defined (data files), how progress is counted from game events without slowing the server, where
progress is saved, how rewards are never lost, how they are shown, and how the web API lists them.

## 2. Requirements

| # | Requirement |
|---|---|
| Q1 | Progress is per player: per member for a game's quests, per account for network-wide advancements. It is saved with the player's data. |
| Q2 | Definitions are data (files), checked when the server starts, and listed by the web API. |
| Q3 | Progress comes only from what the server sees happen, never from anything the client claims. |
| Q4 | An event costs work only for players who have an active objective that could count it. |
| Q5 | Changing a quest's definition does not corrupt the progress of players who are in the middle of it. |
| Q6 | A reward is never lost: not when the inventory is full, not on a crash. |
| Q7 | Daily and weekly quests reset without a scheduled job. |
| Q8 | Other systems can add objective types, conditions and rewards, and report progress for custom objectives. |
| Q9 | A quest or advancement removed from the content keeps its players' progress, unchanged. |

## 3. Non-goals

| Not in this design | Who does it |
|---|---|
| NPCs, their dialogues and choices | [NPCs and dialogue](../npcs/README.md). They tell this engine "the player talked to X". |
| The quest log menu | [menus](../menus/README.md). This design says what the log shows. |
| Cutscenes | [NPCs §4.10](../npcs/README.md#410-cutscenes) |
| Skills and collections | [skills and collections](../skills/README.md). They provide conditions and rewards to this engine. |

## 4. Concepts

| Concept | Meaning |
|---|---|
| **Quest definition** | What a quest or an advancement is: its stages, conditions, rewards, repeat rule. An entry of the `quests` registry. |
| **Kind** | `quest` (offered, accepted, tracked) or `advancement` (starts by itself, shown in the advancement screen). |
| **Scope** | `member`: progress belongs to the player's profile in one game. `account`: progress belongs to the player, in every game (network-wide advancements); such quests are network-wide entries, defined in shared content ([registry §4.4](../registry/README.md#44-ids)). |
| **Stage** | A step of a quest. Stages are done in order; a stage is complete when all its objectives are (or any, if the stage says so). |
| **Objective** | Something to do, with a target count: "kill 10 `pyrocube:cave_spider`". Built from an **objective type**. |
| **Condition** | Something that must be true to start: "quest X completed", "mining level 5". Built from a **condition type**. |
| **Reward** | Something given at the end: an item, coins, skill XP, another quest started. Built from a **reward type**. |
| **Progress** | Per player: which quests are active, at which stage, with which counts; which are completed and when. |

## 5. Definitions

### 5.1 A quest in a data file

```json
{
  "id": "pyrocube:spider_trouble",
  "kind": "quest",
  "scope": "member",
  "name": {"text": "Spider Trouble"},
  "description": [{"text": "The elder wants the caves cleared."}],
  "category": "pyrocube:village",
  "requires": [
    { "type": "pyrocube:quest_completed", "quest": "pyrocube:welcome" },
    { "type": "pyrocube:skill_level", "skill": "pyrocube:combat", "level": 5 }
  ],
  "start": { "type": "pyrocube:offered_by", "npc": "pyrocube:elder" },
  "stages": [
    {
      "text": {"text": "Clear the caves"},
      "objectives": [
        { "type": "pyrocube:kill", "entity": "pyrocube:cave_spider", "count": 10 }
      ]
    },
    {
      "text": {"text": "Report to the elder"},
      "objectives": [
        { "type": "pyrocube:deliver", "npc": "pyrocube:elder", "item": "pyrocube:spider_fang", "count": 3 }
      ]
    }
  ],
  "rewards": [
    { "type": "pyrocube:item", "item": "pyrocube:flame_sword" },
    { "type": "pyrocube:money", "amount": 500 },
    { "type": "pyrocube:skill_xp", "skill": "pyrocube:combat", "amount": 250 }
  ],
  "repeat": "never",
  "time_limit": null,
  "on_change": "restart_stage"
}
```

### 5.2 Fields

| Field | Default | Meaning |
|---|---|---|
| `id` | required | The registry id, forever ([registry §4.4](../registry/README.md#44-ids)). |
| `kind` | `quest` | `quest` or `advancement` (§9). |
| `scope` | `member` | `member` or `account` (§4). |
| `name`, `description` | required, none | Shown in the log, the tracker, the advancement screen, the web API. |
| `category` | none | Groups quests in the log, and advancements into tabs (§9). |
| `requires` | none | Conditions, all of which must be true to start (§6.2). |
| `start` | `auto` for advancements, required for quests | How it starts (§8.3). |
| `stages` | required, at least one | Done in order. Each has `text` (shown while active), `objectives`, and `mode`: `all` (default) or `any`. |
| `rewards` | none | Given at completion, in order (§8.2). |
| `repeat` | `never` | `never`, `daily`, `weekly`, or `{"cooldown": "12h"}` (§8.4). |
| `time_limit` | none | Time to finish once started, else it fails (§8.5). |
| `on_change` | `restart_stage` | What happens to players in progress when the definition's structure changes (§8.6). |
| `hidden` | false | Not shown before it starts (secret advancements). |
| `icon` | none | An item id, for the log and the advancement screen. |

Quests are loaded like items: `Quests.loadContent("content/quests")` reads every JSON file of the
folder from the jar, and every reference (items, entities, NPCs, other quests, the types of
objectives, conditions and rewards with their parameters) is checked in the registry's validation
step, which stops the start on any error ([registry §4.6](../registry/README.md#46-validation)).

## 6. Building blocks

Objectives, conditions and rewards are built from **types**, each in its own registry, each with a
parameter codec, the same pattern as mechanics ([mechanics §4.1](../mechanics/README.md#41-mechanic)).
Any system can register new types (Q8).

### 6.1 Objective types

```java
/** Counts one kind of thing a player does. */
public interface ObjectiveType<P, E extends Event> extends Keyed {
    Codec<P> params();

    /** The event this objective counts. The engine listens to it once, for every player. */
    Class<E> event();

    /** Who the event counts for, or null. */
    Player player(E event);

    /** How much {@code event} adds to an objective with {@code params}; 0 if it does not match. */
    int amount(P params, E event);

    /** The target count of an objective with {@code params}. */
    int target(P params);
}
```

| Type | Parameters | Counts |
|---|---|---|
| `pyrocube:kill` | `entity` (custom entity id or vanilla type), `count` | kills by the player (the combat system's kill event) |
| `pyrocube:collect` | `item`, `count` | items picked up or crafted by the player, not items moved between containers |
| `pyrocube:deliver` | `npc`, `item`, `count` | items handed to the NPC: taken from the inventory at the moment they count (§12) |
| `pyrocube:talk` | `npc` | talking to the NPC |
| `pyrocube:reach` | `world`, `position`, `radius` | being within `radius` of a position (checked on movement, at most once per second per player) |
| `pyrocube:enter_region` | `region` | entering the region (`RegionEnterEvent`, [regions §4.5](../regions/README.md#45-enter-and-leave)) |
| `pyrocube:break` | `block`, `count` | blocks broken |
| `pyrocube:use_ability` | `ability` (name or item), `count` | `AbilityUsedEvent` ([mechanics §4.9](../mechanics/README.md#49-events)) |
| `pyrocube:custom` | `key`, `count` | `Quests.trigger(player, key, amount)`, called by any system |

`pyrocube:custom` lets a system report progress without writing an objective type: the island
system calls `Quests.trigger(player, "pyrocube:island_upgraded", 1)`.

### 6.2 Conditions

```java
public interface ConditionType<P> extends Keyed {
    Codec<P> params();
    boolean test(Player player, P params);
}
```

`pyrocube:quest_completed {quest}`, `pyrocube:quest_active {quest}`, `pyrocube:has_item {item, count}`,
`pyrocube:skill_level {skill, level}` (skills system), `pyrocube:permission {node}` (permissions
system). A condition is evaluated when the engine needs it (§8.3), never on a timer.

### 6.3 Rewards

```java
public interface RewardType<P> extends Keyed {
    Codec<P> params();
    /** Gives it; false if it cannot be given now (inventory full), so it is kept for later. */
    boolean give(Player player, P params);
    /** For the log and the completion message: "Flame Sword", "500 coins". */
    Component describe(P params);
}
```

`pyrocube:item {item, count}`, `pyrocube:money {amount, currency}` (economy; without `currency`, the
game's main currency), `pyrocube:skill_xp {skill,
amount}` (skills), `pyrocube:start_quest {quest}`, `pyrocube:unlock {key}` (recipes, areas).

### 6.4 How a quest starts

| `start.type` | Starts when |
|---|---|
| `auto` | its conditions are true, checked at join and whenever something that conditions depend on changes (§8.3) |
| `pyrocube:offered_by {npc}` | the player talks to the NPC and accepts |
| `pyrocube:item_used {item}` | the player uses the item (a quest scroll) |
| `pyrocube:reward` | another quest's `start_quest` reward |
| `pyrocube:command` | staff or a system starts it with `Quests.start(player, quest)` |

## 7. Progress

Progress is saved in two [data sections](../storage/README.md#44-sections), one per scope, both with
the API category `quests`:

| Section | Scope | Holds |
|---|---|---|
| `pyrocube:quests` | member | the progress of quests and advancements of scope `member` |
| `pyrocube:account_quests` | account | the progress of those of scope `account` |

Both have the same shape:

```
{
  active: {
    "pyrocube:spider_trouble": {
      stage: 0,                          // index in stages
      progress: [7],                     // one count per objective of the stage
      started: 1765101600000,            // epoch milliseconds
      shape: "c41f"                      // the definition's structure when started (§8.6)
    }
  },
  done: {
    "pyrocube:welcome": { times: 1, last: 1765015200000 }
  },
  failed: {
    "pyrocube:timed_delivery": { times: 1, last: 1765020000000 }
  },
  pending_rewards: [                     // rewards that could not be given yet (§8.2)
    { quest: "pyrocube:spider_trouble", reward: { type: "pyrocube:item", item: "pyrocube:flame_sword" } }
  ],
  tracked: "pyrocube:spider_trouble"     // the quest shown in the sidebar
}
```

* Progress of a quest no longer registered stays in the section, unchanged, and is ignored (Q9). If
  the quest comes back, so does the progress.
* While the player plays, progress is an object in memory, changed only on the player's tick thread,
  and saved with the rest of the player's data ([storage §5.4](../storage/README.md#54-saving)).

## 8. The engine

### 8.1 From events to progress

For every objective type registered, the engine adds **one** listener, for the type's event. When the
event fires:

```
event ──► type.player(event) ──► that player's active objectives of this type (an index per player)
                                   └─ for each: amount = type.amount(params, event)
                                       └─ amount > 0: add, capped at the target; stage complete? (§8.2)
```

* **Each player has an index** of their active objectives by type, rebuilt when a quest starts,
  advances or ends. An event for a player with no matching objective is one map lookup (Q4).
* Events of players who are not loaded (no data session) are ignored.
* Everything runs on the player's tick thread, where the events fire.

### 8.2 Completing a stage and a quest

* A stage is complete when all its objectives reached their target (or any, with `mode: any`). The
  next stage starts with its counts at 0, and the player is told ("Report to the elder").
* After the last stage, the quest is **completed**, on the tick thread, in this order:
  1. the quest moves from `active` to `done` (`times` + 1, `last` = now);
  2. each reward is given; a reward that cannot be given now (`give` returns false: the inventory is
     full) goes to `pending_rewards`;
  3. `QuestCompleteEvent` fires (other systems, advancements that depend on quests);
  4. quests that start `auto` are checked again (§8.3), and `start_quest` rewards start theirs;
  5. the player sees the completion: chat message, sound, toast (§10).
* **Rewards and completion are saved together.** They are changed in memory in the same tick and
  saved by the same save, which writes the account and the member in one transaction
  ([storage §5.4](../storage/README.md#54-saving)). A crash before the save loses both, and the
  player can complete the quest again; it can never keep the reward and the quest's availability,
  or lose the reward and keep the completion (Q6).
* **Pending rewards** are claimed from the quest log, or with a command, when there is room. They are
  never dropped on the ground, where they would be lost when the chunk unloads.

### 8.3 Starting

* **Offered quests** (`offered_by`, `item_used`): the NPC or the item asks the engine whether the
  quest is available (conditions true, not active, repeat rule allows it), and if the player accepts,
  starts it.
* **`auto` quests and advancements** are checked:
  * when the player joins;
  * after a quest completes;
  * when a system says something conditions depend on changed: `Quests.recheck(player)`, called by
    skills when a level changes, by economy when coins change, and so on.

  Only the definitions whose conditions mention what changed need checking. The engine indexes `auto`
  definitions by the condition types they use, so a skill level change checks only definitions with a
  `skill_level` condition.
* Starting writes the quest into `active` with stage 0, counts at 0 and its current `shape`.

### 8.4 Repeating quests

No scheduled job resets anything (Q7). Whether a repeatable quest is available is computed when it
is asked:

| `repeat` | Available again when |
|---|---|
| `never` | never, once in `done` |
| `daily` | `done.last` is before the last daily reset (00:00 UTC, one time for the whole network) |
| `weekly` | `done.last` is before the last weekly reset (Monday 00:00 UTC) |
| `{"cooldown": "12h"}` | `done.last` + 12 hours is in the past |

The reset time is one setting of the network (UTC), so every server agrees, whatever its time zone.

### 8.5 Time limits

A quest with a `time_limit` fails if it is not completed in time after `started`. It is checked when
the quest makes progress, when the player joins, and by one timer per player for their earliest
deadline. A failed quest moves from `active` to `failed`, and can be started again if its repeat rule
allows it.

### 8.6 When a definition changes

Players can be in the middle of a quest when its definition changes. The counts in `progress` are by
position (one per objective of the stage), so if stages or objectives were added, removed or reordered
they would count for the wrong objective (Q5).

* The **shape** of a definition is a short hash of its structure: the number of stages, and for each
  objective its type and target-defining parameters. Changing texts, rewards or conditions does not
  change it.
* Progress stores the shape it was started with. When the player's data loads, a different shape
  applies the definition's `on_change`:

| `on_change` | Players in progress |
|---|---|
| `restart_stage` (default) | stay at the same stage if it still exists, with its counts at 0; otherwise go to the last stage |
| `reset` | start the quest again from stage 0 |
| `complete` | complete it at once, with its rewards (for a quest that became impossible) |

### 8.7 Chains and branches

**Chains** are quests that start when another is completed, with the condition
`pyrocube:quest_completed`. The quest log groups a chain under its first quest and shows "Part 2 of
5".

**Branches** let a stage lead to different next stages:

```json
"stages": [
  { "id": "decide", "text": "Decide the fate of the stolen relic", "choice": {
      "options": [
        { "id": "return", "text": "Return it to the Elder", "next": "elder" },
        { "id": "sell",   "text": "Sell it to the smuggler", "next": "smuggler" } ] } },
  { "id": "elder",    "...": "...", "next": "end" },
  { "id": "smuggler", "...": "...", "rewards": [ { "type": "pyrocube:reputation", "faction": "pyrocube:smugglers", "amount": 50 } ] }
]
```

* A choice is made through an NPC dialogue action (`pyrocube:quest_choose`,
  [NPCs §4.4](../npcs/README.md#44-dialogues)) or a dialog screen opened from the quest log. Only the
  options of the stage the player is at are accepted.
* The choice is saved in the quest's progress (`choices: { decide: "sell" }`), and conditions can test
  it later (`pyrocube:quest_choice`), so other quests and dialogues remember what the player did.
* Choices are final: a branch cannot be changed afterwards, except by a staff reset (§8.11).

### 8.8 Shared quests

Some quests are done together. A definition can set `"shared"`:

| `shared` | Progress | Stored |
|---|---|---|
| none (default) | per player | the player's section |
| `party` | each member keeps their own progress, but **credit is shared**: a kill or a collected item counts for every party member within 30 blocks who has the quest active | each player's section |
| `coop` | one progress for the profile; every member advances it | the profile's shared data, with atomic `$inc` ([storage §5.7](../storage/README.md#57-shared-profile-data)) |

* `coop` progress is read when the quest log opens, and refreshed by a `quests.changed` message after
  each update. Stage completion is decided by the update that crosses the target (the atomic `$inc`
  returns the new value), so two members completing at once complete it once.
* Rewards of a `coop` quest are given to **every** member, each in their own session: the member who
  completes it gets them at once, the others through the mailbox
  ([economy §4.7](../economy/README.md#47-mailbox)).

### 8.9 Bounty boards

Bounty boards give fresh quests every day without writing hundreds by hand. A **template** has
parameters chosen at random from ranges:

```json
{ "id": "pyrocube:bounty/hunt", "pool": "pyrocube:hub_board", "repeat": "daily",
  "random": { "mob": ["pyrocube:cave_spider", "pyrocube:graveyard_zombie"], "count": [10, 25] },
  "objectives": [ { "type": "pyrocube:kill", "entity": "${mob}", "count": "${count}" } ],
  "rewards": [ { "type": "pyrocube:money", "amount": "${count * 40}" } ] }
```

* The board shows N quests drawn from its pool, chosen with a random generator **seeded by the player
  uuid and the day**. Every server computes the same offer for the same player and day, so nothing is
  stored until the player accepts one.
* Accepting saves the quest with its chosen parameters in the player's progress, so the quest stays
  the same even if the template changes.
* One reroll per day, for coins.

### 8.10 Seasonal quests

Quests can belong to an event, with a feature flag
([registry §4.12](../registry/README.md#412-feature-flags)):

* `"enabled_if": "event:winter"`: the quest can be started only while the flag is on. Progress made
  is kept after the event; an unfinished event quest can be finished at the next occurrence, or never,
  as the definition says (`"expires_with_flag": true` fails it when the flag turns off).
* Event quests usually reward an event currency ([economy §4.1](../economy/README.md#41-currencies)),
  spent in an event shop that is itself behind the flag.

### 8.11 Abandoning and resetting

* `/quest abandon <quest>` (or from the log) removes an active quest and its progress after a
  confirmation. Main story quests can be marked `"abandonable": false`.
* An abandoned quest can be started again after its normal availability; repeatable quests count the
  abandon as an attempt for the day.
* **Staff reset** (`/quest reset <player> <quest>`) clears a quest's `done`, choices and progress,
  for broken states after a bug. It is recorded in `staff_actions`.

### 8.12 Tracking and waypoints

* A player tracks up to 3 quests; the sidebar shows them ([HUD §4.3](../hud/README.md#43-sidebar)).
* Objectives with a place (talk to an NPC, reach a position, enter a region, a spawn zone for kills)
  give the **objective compass** a target: a direction arrow and a distance on the HUD
  ([HUD §4.8](../hud/README.md#48-objective-compass)), for the first tracked quest.
* Objectives in another world show the world's name instead of a distance; in another game, nothing.
* `/quest path` draws a short particle trail toward the target for 10 seconds, every 30 seconds at
  most.

## 9. Advancements

Advancements are quest definitions with `kind: advancement`. They use the same engine (conditions,
objectives, rewards, progress), and differ in how they start and are shown:

* **They start by themselves** (`start` is `auto`) and are never "accepted". Most have one stage.
* **They are shown in the vanilla advancement screen**, through Minestom's advancement api
  (`AdvancementTab`, `Advancement`). Each `category` is a tab; each advancement has its icon (an
  item), its frame (task, goal, challenge) and its parent (the advancement whose completion it
  follows, which the screen draws as a tree).
* **Minestom's advancement tabs show the same state to every viewer**, and progress is per player.
  Each player therefore gets their own tabs, built from their progress when they join, updated when
  they progress, and removed when they leave.
* **A toast** (Minestom's `Notification`) announces a completed advancement, as in vanilla.
* **Network-wide advancements** have `scope: account`: they are saved with the account, so they are
  the same in the lobby, alpha and beta ("Play every game of the network").
* **Hidden** advancements are not in the tab until completed.

## 10. Presentation

| Where | What |
|---|---|
| **Sidebar** | The tracked quest: its name, the text of its stage, each objective with its count ("Cave Spiders 7/10"). Minestom's `Sidebar`, through the [HUD's sidebar](../hud/README.md#43-sidebar). |
| **Chat** | Quest started, stage complete, quest complete with its rewards, quest failed. |
| **Toasts** | Completed advancements. |
| **Quest log** | A menu (menus system): active quests with their progress, available quests, completed quests by category, pending rewards to claim, a button to track a quest. |
| **Advancement screen** | Advancements (§9). |
| **Sounds** | Stage and quest completion. |

## 11. In the web API

* **Definitions** are published by the registry and served at `/v1/resources/{game}/quests` (account quests under `network`): id, kind,
  scope, name, description, category, stages with their texts and objectives, rewards described,
  repeat rule. Hidden advancements are published without their name and description.
* **Progress** is part of the member (`member` scope) and of the player (`account` scope) in the web
  API, if the player allows the `quests` category ([web API §7](../web-api/README.md#7-privacy)).

## 12. Integrity

* **Only server events count** (Q3): kills come from the combat system, items from server-side
  pickups, positions from the server's own player positions. Nothing comes from a client message
  that says "I did it".
* **Deliveries take the items when they count.** Taking the items and adding to the count happen in
  the same tick, in memory, and are saved together, so a delivery cannot be counted without the items
  being taken, or the reverse.
* **Collecting counts pickups and crafting, not moving items between containers**, so the same items
  cannot be counted twice by putting them in a chest and taking them out.
* **Farming objectives:** a kill objective can require that the entity was not spawned by a player
  (`natural: true`), when spawners or eggs could make it trivial. The mob system says how an entity
  was spawned.
* Parameters are checked at start like every definition; a quest whose rewards reference an unknown
  item never loads.

## 13. Where the code lives

| What | Module | Package |
|---|---|---|
| `QuestDefinition`, `ObjectiveType`, `ConditionType`, `RewardType`, `Quests` (REGISTRY, loadContent, start, trigger, recheck), the events | `core:api` | `net.pyrocube.core.api.quest` |
| The engine: listeners, per-player index, completion, the two sections | `core:api` | `net.pyrocube.core.api.quest` |
| The general types of §6 | `core:api` | `net.pyrocube.core.api.quest.builtin` |
| The advancement screen and the tracker | `core:api` | `net.pyrocube.core.api.quest` |
| Quests and advancements of a game | the game's module | `src/main/resources/content/quests/` |
| Network-wide advancements | `core:api` resources, so every server has them | `content/quests/` |

## 14. Alternatives considered

| Alternative | Why not |
|---|---|
| **Two systems, one for quests and one for advancements** | The same conditions, objectives, progress and rewards would be written twice. They differ only in how they start and are shown. |
| **A listener per active objective per player** | Thousands of listeners added and removed as quests progress. One listener per objective type and an index per player do the same with one lookup (Q4). |
| **Progress kept as a log of events, replayed** | Very flexible, but grows forever and replaying costs on every join. Counts are what is needed. |
| **A scheduled job that resets daily quests** | It must run on exactly one server, at the right time, for every player, including offline ones. Computing availability from `last` when asked needs nothing (Q7). |
| **Matching progress to objectives by id instead of position** | Every objective would need an id in the data files, which designers would have to keep stable. The shape hash finds changes without asking anything of designers. |
| **Vanilla's own advancement data and triggers** | Vanilla's triggers describe vanilla gameplay, which Minestom does not run. Only the screen is reused. |

## 15. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Are there quests shared by a co-op or a party, with one progress for everyone? | yes, answered by §8.8: `party` shares credit, `coop` shares one progress in the profile's shared data. |
| Q2 | How many quests can be active at once? | 10, to keep the log and the index small |
| Q3 | What time is the daily reset? | 00:00 UTC |
| Q4 | Do NPC dialogues choose between branches of a quest? | yes, answered by §8.7: branches chosen through dialogue actions or the quest log. |

## 16. Testing plan

* **Loading:** a valid file registers its quests; an unknown item, entity, quest or type, or bad
  parameters, stop the start with the file and the path.
* **Progress:** events count only for the right player, the right objective and up to the target; an
  event for a player with no matching objective does no work beyond the lookup.
* **Stages:** completing the objectives of a stage starts the next with zero counts; `mode: any`
  completes with one objective.
* **Completion:** quest moved to `done`, rewards given, `QuestCompleteEvent` fired, follow-up quests
  started, all in one tick.
* **Full inventory:** an item reward goes to `pending_rewards` and is given when claimed with room.
* **Repeats:** a daily quest completed before the reset is available after it, not before; a cooldown
  quest becomes available exactly after its cooldown.
* **Time limits:** an expired quest fails at the next check, also after a rejoin.
* **Definition changes:** a changed shape applies `restart_stage`, `reset` and `complete` as
  described; a text-only change keeps the progress.
* **Removed quests:** progress of an unregistered quest survives a load and a save unchanged.
* **Advancements:** two players see their own progress in their own tabs; an account advancement
  completed on one server is complete on another.
* **Deliveries:** items are taken in the same tick as the count, and not taken if the objective is
  already complete.
