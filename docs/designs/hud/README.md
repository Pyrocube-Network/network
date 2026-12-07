# Scoreboard, tab list and HUD

**Status:** Draft, 2026-12-07. **Depends on:** [Resource pack](../resource-pack/README.md) (the HUD
font). **Used by:** [stats](../stats/README.md), [mechanics](../mechanics/README.md) (feedback),
[quests](../quests/README.md) (tracker), [regions](../regions/README.md) (location),
[economy](../economy/README.md) (money), [permissions](../permissions/README.md) (rank prefixes),
[moderation](../moderation/README.md) (vanish). **Code:** `core:api`, package
`net.pyrocube.core.api.hud` (not written yet).

## 1. Purpose

Several systems want the same few places on the player's screen: the action bar (health and mana, but
also "Not enough mana"), the sidebar (location, money, quest tracker, events), the tab list (ranks,
header and footer), boss bars, titles. If each writes them directly, they overwrite each other. The
HUD system **owns** these places, and systems **contribute** to them.

## 2. Requirements

| # | Requirement |
|---|---|
| H1 | One owner per screen element; systems contribute content, with priorities. |
| H2 | Only what changed is sent. |
| H3 | A short message (a refusal, a level up) can take a place for a moment and give it back. |
| H4 | Everything is per player; nothing blocks the tick thread. |
| H5 | Hidden players (vanished staff) are hidden everywhere the HUD draws players. |

## 3. Non-goals

* **Menus**: [menus](../menus/README.md).
* **Chat**: [social](../social/README.md).
* **Fully custom screens** drawn with resource-pack tricks (custom inventories as textures); fonts are
  used for icons only.

## 4. Design

### 4.1 Contributors

A system registers a contributor for an element, with a priority. The HUD asks contributors for their
content when they say it changed (`hud.invalidate(contributor)`), and for time-based content once a
second.

```java
Hud.sidebar().register(new QuestTracker(), 50);
Hud.of(player).actionBar().flash(Component.text("Not enough mana", RED), 40); // 2 seconds
```

### 4.2 Action bar

The action bar has three parts: **left**, **center** and **right**.

| Part | Default content | Contributor |
|---|---|---|
| left | `❤ 850/1000` | stats (health) |
| center | `❈ 250 Defense` | stats (defense) |
| right | `✎ 300/300 Mana` | stats (mana) |

* A **flash** replaces the center for a number of ticks: mechanics feedback ("-50 Mana (Blink)"), "On
  cooldown". A newer flash replaces an older one (H3).
* The action bar disappears on the client after a few seconds, so it is sent again every second, and
  at once when a part changes.

### 4.3 Sidebar

One Minestom `Sidebar` per player, made of **sections** given by contributors, in priority order:

```
 GAME TITLE            title: the game
 12/07/26  alpha-2  date and instance                        (hud)
                       
 ⏣ Spider Caves        location                                 (regions)
                       
 Purse: 1,250,000      the game's main currency                 (economy)
                       
 Spider Trouble        tracked quest and its objectives          (quests)
  Cave Spiders 7/10
                       
 pyrocube.net          footer                                    (hud)
```

* A section is a list of lines; empty sections are left out, with their blank line.
* The sidebar has at most 15 lines. If the sections need more, the lowest priorities lose lines
  first.
* Lines are compared with what the player has, and only changed lines are sent (H2).
* Score numbers on the right are hidden (the number format of the objective is blank).

### 4.4 Tab list

* **Header and footer** per game: the network name, the game and instance, links. Contributed like
  sidebar sections.
* **Entries:** every player on the instance, with their rank prefix and colour
  ([permissions](../permissions/README.md)), sorted by rank weight then name. Minestom `Team`s give the
  prefix, colour and order (the client sorts by team name, so team names start with the rank weight).
  The same teams give the name tag above players.
* **NPCs** that are player entities are never listed ([NPCs §4.2](../npcs/README.md#42-npc-entities)).
* **Vanished** players are not listed, and not visible, for players without the permission to see
  them (H5).

### 4.5 Boss bars and titles

* **Boss bars**, through Adventure's `BossBar`: a boss's health, a timed event. The HUD keeps the list
  of each player's bars, at most three, by priority.
* **Titles** (level up, quest complete) are queued: a new title waits for the current one to finish,
  so two systems do not cut each other.

### 4.6 Icons

Icons (❤, ✎, custom symbols) come from a font of the resource pack, `pyrocube:hud`, in the Unicode
private use area, so they look the same on every client ([resource pack §4.4](../resource-pack/README.md#44-fonts-for-the-hud)).
Components use that font for icons only; text stays in the default font.

### 4.7 Name tags

The name above a player shows more than the name:

```
[SUPPORTER] Notch ⚔42       ← prefix: rank, suffix: level (profile level) and mode icon
     850 ❤                  ← below the name: health
```

* Prefix and suffix come from a **team per player** (Minestom `Team`), the only way to decorate the
  vanilla name tag. The tab list uses the same teams (§4.4), so both always agree.
* Health below the name uses a scoreboard objective shown `BELOW_NAME`, updated when health changes,
  at most twice a second.
* Guild tags ([social §4.6](../social/README.md#46-guilds)) are added to the suffix if the player
  chooses to show it.
* Vanished staff and NPCs have no team entry.

### 4.8 Objective compass

When a tracked quest has a target ([quests §8.12](../quests/README.md#812-tracking-and-waypoints)), the
**center** of the action bar shows its direction and distance:

```
❤ 850/1000     ⬈ Elder Maren 34m     ✎ 300/300 Mana
```

* The arrow is one of 8 glyphs chosen from the angle between the player's yaw and the target, updated
  4 times a second while the target is set.
* Other systems can set a target too (a party member's position, a world event, a hunt boss):
  `Hud.compass(player).set(key, target, priority)`. The highest priority wins.
* Flashes (§4.2) take the center for their duration and then give it back.
* Players can turn the compass off in their settings (§4.12).

### 4.9 Toasts

Toasts (the advancement popup in the top right corner) announce things that deserve more than a chat
line and less than a title: a collection tier, a rare drop, a new recipe.

* Sent with Minestom's `Notification` (a temporary advancement), with an icon item, a frame (task,
  goal, challenge) and a short text.
* Queued per player, at most one every 2 seconds, so ten unlocks at once do not flood the screen; the
  queue drops entries older than 30 seconds.
* Each kind of toast can be turned off in the settings (§4.12).

### 4.10 Countdowns

One api for every "something happens in N": a restart ([servers §4.10](../servers/README.md#410-scheduled-restarts)),
a world event ([mobs §4.12](../mobs/README.md#412-world-events)), a dungeon timer, an auction ending
that the player bid on.

```java
Hud.countdown(audience, Key.key("pyrocube:restart"), Component.text("Restart in"), Duration.ofMinutes(5), BossBar.Color.RED);
```

* A countdown is a boss bar whose progress decreases and whose text shows the time left, updated
  every second. Several countdowns stack in the boss bar area, at most 3 at a time, by priority.
* At 10 seconds, a title shows the last seconds for countdowns that ask for it.

### 4.11 Glyph bars

Bars drawn with font glyphs ([resource pack §4.4](../resource-pack/README.md#44-fonts-for-the-hud)):
an ability's charge ([mechanics §4.14](../mechanics/README.md#414-charged-channelled-and-toggled-abilities)),
a channel, a fishing minigame, a cooldown.

* A bar is a fixed number of segments, each a glyph (empty, half, full), drawn in the action bar
  center like a flash, or above the hotbar with negative-space shifts in the font.
* `Hud.bar(player, key).show(fraction, colour)`; it disappears 1 second after its last update.

### 4.12 Player settings

A player chooses what the HUD shows, in a settings menu, saved in the account section
`pyrocube:hud_settings`:

| Setting | Default |
|---|---|
| sidebar sections shown, and their order | all |
| objective compass | on |
| damage indicators: all, mine, none ([stats §4.8](../stats/README.md#48-display)) | mine |
| toasts per kind | on |
| other players' particles: all, reduced, none ([mechanics §4.16](../mechanics/README.md#416-visuals)) | all |
| compact numbers (`1.2M` instead of `1,200,000`), also the default number format of placeholders ([placeholders §4.4](../placeholders/README.md#44-formats)) | on |

Settings are account-wide, so they follow the player to every game.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Hud`, contributors, action bar, sidebar, tab list, boss bars, titles | `core:api` | `net.pyrocube.core.api.hud` |
| Contributions | each system | its own package |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Each system writes the screen itself** | They overwrite each other's action bar and sidebar lines (H1). |
| **Resending the whole sidebar every second** | Several packets per line for every player every second, for content that rarely changes (H2). |
| **Custom-drawn HUD with negative-space fonts everywhere** | Fragile across client settings (GUI scale, fonts), and hard to change. Used only for icons. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Can players hide parts of the HUD (settings)? | not in this version |

## 8. Testing plan

* Two contributors to the sidebar in priority order; overflow cuts the lowest priority.
* Only changed lines are sent after an update.
* A flash replaces the center of the action bar and gives it back after its duration.
* Tab list order follows rank weight; vanished players are hidden from those without permission.
* Titles queue without cutting each other.
