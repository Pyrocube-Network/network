# NPCs and dialogue

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md),
[Menus §4.5](../menus/README.md#45-dialogs) (dialog screens), [Quests](../quests/README.md)
(conditions, rewards, talk and deliver objectives), [Economy](../economy/README.md) (shops),
[HUD](../hud/README.md) (tab list). **Code:** `core:api`, package `net.pyrocube.core.api.npc` (not
written yet).

## 1. Purpose

NPCs give the world its people: the elder who gives quests, the merchant who sells, the guide who
explains. This design defines NPCs as content placed in worlds, how they look (including player
skins), how players interact with them, **dialogues** with choices, and how they connect to quests
and shops.

## 2. Requirements

| # | Requirement |
|---|---|
| X1 | NPCs and dialogues are content; moving an NPC is editing a file, not the world. |
| X2 | NPCs can look like players (skins) without appearing in the tab list. |
| X3 | Dialogue choices cannot be forged: only choices the player was offered are accepted. |
| X4 | Dialogues reuse quest conditions and rewards; no second language for the same things. |
| X5 | An NPC can be visible to some players only (it appears after a quest). |

## 3. Non-goals

* **Daily schedules** (NPCs going home at night). NPCs stand in place or patrol a path (§4.7).
* **Voice.** Cutscenes are short camera moves (§4.10), not cinematics.

## 4. Design

### 4.1 NPC definitions

```json
{
  "id": "pyrocube:elder",
  "name": {"text": "Elder Maren", "color": "yellow"},
  "world": "hub",
  "position": [12.5, 71, -40.5], "yaw": 180,
  "look": { "skin": { "texture": "ewogIC…", "signature": "kQ2…" } },
  "on_click": { "dialogue": "pyrocube:elder_intro" },
  "visible_if": [ { "type": "pyrocube:quest_completed", "quest": "pyrocube:welcome" } ]
}
```

* Loaded from `content/npcs/<world>.json` into the `npcs` registry, and spawned when the world opens.
  They are **not** stored in the world (X1): PUMP never sees them, so moving one is editing its
  position.
* `look` is a player skin, or an entity type (`"entity": "minecraft:villager"`).
* `on_click`: a dialogue, a shop ([economy §4.8](../economy/README.md#48-npc-shops)), a menu, or
  quests to offer.
* `visible_if` uses quest conditions; the NPC is shown only to players for whom they are true (X5),
  rechecked when quests change.

### 4.2 NPC entities

* Player-shaped NPCs are entities of type player with the skin in their player info, **not listed** in
  the tab list (X2). Their name is shown by a `TextDisplay` above them, since player name tags are
  limited and tied to the tab list.
* Other NPCs are entities of their type, with a custom name.
* Visibility per player uses Minestom viewers: NPCs with conditions are not auto-viewable and are shown
  to each player who meets them.
* NPCs turn their head toward the nearest player within 8 blocks, every few ticks, only while someone
  is near.
* Clicks: `PlayerEntityInteractEvent` and attacks on an NPC both count as a click (left and right).
  NPCs cannot be damaged.

### 4.3 Interaction

On click, in order:

1. a quest stage waiting for this NPC (`talk`, `deliver`) is progressed first
   ([quests §6.1](../quests/README.md#61-objective-types)): `NpcTalkEvent` and deliveries;
2. else quests this NPC offers that are available are proposed;
3. else its `on_click`.

### 4.4 Dialogues

Dialogues are content in the `dialogues` registry:

```json
{
  "id": "pyrocube:elder_intro",
  "start": "hello",
  "nodes": {
    "hello": {
      "lines": [ { "text": "Welcome, traveller." }, { "text": "The caves have grown dangerous.", "delay": 30 } ],
      "choices": [
        { "text": "How can I help?", "next": "quest", "if": [ { "type": "pyrocube:quest_available", "quest": "pyrocube:spider_trouble" } ] },
        { "text": "Goodbye." }
      ]
    },
    "quest": {
      "lines": [ { "text": "Clear the spiders, and I will reward you." } ],
      "actions": [ { "type": "pyrocube:start_quest", "quest": "pyrocube:spider_trouble" } ]
    }
  }
}
```

* **Lines** are sent in chat as `[NPC] Elder Maren: Welcome, traveller.`, each after its `delay` in
  ticks, so the dialogue reads at a natural pace.
* **Choices** are shown in a multi-action dialog screen ([menus §4.5](../menus/README.md#45-dialogs)).
  Choices whose `if` conditions fail are not offered. The answer is accepted only if it is one of the
  choices of the node the player is at (X3).
* **Actions** run when a node is entered: they are reward types of the quest system (start a quest,
  give an item, coins, unlocks) plus a few of dialogues (open a shop, open a menu, set a flag,
  teleport) (X4).
* **Flags:** a member section `pyrocube:npc_flags` keeps named flags (`pyrocube:met_elder`) that
  conditions can test, for dialogues that remember.
* Walking more than 8 blocks away ends the dialogue.

### 4.5 Placeholders

Dialogue lines, NPC names and holograms can include values of the player:

| Placeholder | Value |
|---|---|
| `{player}` | the player's name |
| `{money}`, `{money:pyrocube:gems}`, `{bank:pyrocube:coins}` | the game's main currency held, any currency held, a bank balance ([economy §4.21](../economy/README.md#421-costs-and-payments)) |
| `{skill:pyrocube:mining}` | a skill level |
| `{quest:pyrocube:spider_trouble:kill_spiders}` | an objective's progress ("7/10") |
| `{reputation:pyrocube:villagers}` | a reputation tier name (§4.8) |

* Placeholders are registered by systems (`Placeholders.register(key, function)`), resolved on the
  player's tick thread when the text is sent, and become plain text: a placeholder can never inject
  formatting or clickable components.
* Lines can also be **conditional** (`"if": [...]` on a line), so an NPC greets a returning player
  differently.

### 4.6 Travelling merchants

Some NPCs appear only at times, with a stock that changes:

```json
{ "id": "pyrocube:travelling_merchant", "schedule": { "every": "2h", "stay": "20m" },
  "positions": [ [10, 70, 5], [-40, 68, 120], [88, 72, -30] ],
  "shop": { "pool": "pyrocube:merchant_pool", "entries": 6 } }
```

* At each window, every server computes the same position and stock from a random generator seeded by
  the window's start time, so every instance of the game agrees without talking.
* The stock is drawn from a pool of shop entries with weights; limits per player apply per window
  ([economy §4.8](../economy/README.md#48-npc-shops)).
* A network event announces the arrival ([messaging §4.9](../messaging/README.md#49-network-events)),
  and the HUD compass can point to it.

### 4.7 Patrols

NPCs can walk a path instead of standing still:

* `"patrol": { "points": [[...], [...]], "speed": 0.6, "wait": 60, "loop": true }`: the NPC walks from
  point to point with Minestom's pathfinding, waiting at each.
* It stops and faces the player while a dialogue is open with it, and continues after.
* A patrolling NPC with players near is ticked; with nobody near it stops where it is, so patrols cost
  nothing in empty areas.

### 4.8 Reputation

**Factions** (villagers, miners' guild, smugglers) remember how the player treats them:

* Factions are entries of a `factions` registry, with **tiers** by reputation points: hostile,
  unfriendly, neutral, friendly, honoured, exalted.
* Reputation is a member section `pyrocube:reputation` (`{ faction: points }`), changed by quest
  rewards (`pyrocube:reputation`), dialogue actions and kills of the faction's enemies.
* Dialogue choices, shop entries, quest availability and regions' `entry` can require a tier, through
  the condition `pyrocube:reputation`. Branch choices of quests can raise one faction and lower
  another ([quests §8.7](../quests/README.md#87-chains-and-branches)).
* A reputation menu shows each faction's tier and what the next one unlocks.

### 4.9 Holograms

Floating text in the world (a leaderboard, an info board, a sign above a portal):

* Holograms are content like NPCs (`content/holograms/<world>.json`): a position and lines of text,
  with placeholders (§4.5) and leaderboard lines (`{leaderboard:alpha/pyrocube:mining:1-10}`).
* Each line is a `TextDisplay`; per-player lines (placeholders) are sent per player, shared lines
  once.
* Refreshed every 10 seconds when players are within 32 blocks, never otherwise.

### 4.10 Cutscenes

Short scripted camera moves for important moments (meeting the first boss, finishing the main
story):

* A cutscene is content: keyframes of camera position and rotation over time, with lines of dialogue
  and sounds at times.
* The player is put in spectator mode and made to **spectate an invisible display entity** that the
  server moves along the keyframes with interpolation. Their real position, inventory and game mode
  are restored at the end.
* Cutscenes can always be **skipped** (sneak), are limited to 30 seconds, and are not shown again
  once seen (recorded in `pyrocube:npc_flags`).
* The player is invulnerable during a cutscene, and cutscenes are refused in combat.

### 4.11 NPC editor

In development (`PYRO_DEV=true`):

* `/npc create <id>` places an NPC at the player's position and facing; `/npc move`, `/npc skin
  <player name or url>`, `/npc name`, `/npc dialogue <id>` change it.
* Every command **writes the content file** of the world (`content/npcs/<world>.json`), formatted for
  review, like the region editor ([regions §4.7](../regions/README.md#47-region-editor)).
* `/npc skin` fetches the texture and signature once and stores them in the file, so production never
  calls a skin service.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| NPCs, spawning, visibility, interaction, dialogues | `core:api` | `net.pyrocube.core.api.npc` |
| NPCs and dialogues of a game | the game's module | `content/npcs/`, `content/dialogues/` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **NPCs saved in the world (EntityCodec)** | Moving or changing one means editing the world (X1); content files are reviewable and versioned. |
| **Clickable chat components for choices** | They stay in chat history and can be clicked later or replayed; the dialog screen is clear and answers are checked (X3). |
| **A dialogue scripting language** | Conditions and rewards already exist in quests; dialogues are nodes that use them. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Do skins come from a skin service at build time or are they pasted into the files? | pasted (texture and signature) |

## 8. Testing plan

* An NPC defined in a file appears at its position, is not in the tab list, and moves when the file
  changes and the server restarts.
* An NPC with `visible_if` is seen only by players meeting it, and appears when they do.
* A dialogue answer that was not offered, or for another node, is ignored.
* Clicking an NPC with a waiting `talk` objective progresses the quest before the dialogue.
* Actions of a node run once when it is entered.
