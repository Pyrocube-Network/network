# Moderation

**Status:** Draft, 2026-12-07. **Depends on:** [Storage](../storage/README.md),
[Permissions](../permissions/README.md), [Messaging](../messaging/README.md),
[Social](../social/README.md) (chat log), [Economy](../economy/README.md) (ledger, duplicate
reports), [Menus](../menus/README.md), [HUD](../hud/README.md) (vanish). **Code:** api in
`core:api`, package `net.pyrocube.core.api.moderation`; collections in `core:internal`; ban checks
in `proxy-plugin` (not written yet).

## 1. Purpose

A public network needs staff to deal with players who cheat, abuse, scam or exploit, and with the
consequences of bugs (lost or duplicated items). This design defines punishments and where they are
enforced, reports, staff tools (history, inspecting and restoring inventories, vanish), the chat
filter, and the audit trail of staff actions.

## 2. Requirements

| # | Requirement |
|---|---|
| D1 | A ban keeps the player out of the whole network, checked before they reach a game server. |
| D2 | Punishments follow a reason ladder, so staff are consistent. |
| D3 | Staff can see and fix a player's items without breaking the one-writer rule of storage. |
| D4 | Every staff action is recorded with who, when and why. |
| D5 | Moderation data is never public. |
| D6 | IP data is minimised: hashed, kept briefly. |

## 3. Non-goals

* **A standalone anti-cheat.** Systems report signals from the checks they already make (§4.11);
  client-side detection and packet-level heuristics are not in this design.
* **Appeals.** Handled outside the game (website or Discord); bans show an id to quote.

## 4. Design

### 4.1 Punishments

```
punishments {
  _id: "B-7K2Q9",                     // short id shown to the player
  player: "069a…",
  type: "ban" | "mute" | "kick" | "warn",
  reason: "pyrocube:cheating",
  note: "Killaura in spider caves, report R-1234",
  by: "<staff uuid>" | "console" | "system",
  created: ISODate(…),
  until: ISODate(…) | null,           // null: permanent (bans, mutes)
  revoked: null | { by, at, reason },
  ipHash: null | "…"                  // set for IP bans (§4.5)
}
```

* **Reasons** are content (`content/punishment_reasons.json`): `cheating`, `chat_abuse`, `scamming`,
  `exploiting`, each with a ladder of durations by number of previous punishments for the same reason
  (D2): `cheating: [30d, 90d, permanent]`. Staff choose a reason in a menu; the duration follows.
* **Kicks** and **warnings** are recorded for history; warnings are shown to the player at their next
  join.

### 4.2 Enforcement

| Type | Where |
|---|---|
| ban | the proxy, at login (`LoginEvent`): an active ban denies the login with its reason, end and id (D1). Game servers check again at configuration, in case a ban is issued while the player is connecting. |
| mute | chat ([social §4.1](../social/README.md#41-chat)): the player's active mute is loaded with their session, and checked on every line. |
| kick | a message to the proxy, which disconnects the player from the network |

When a punishment is issued or revoked, a `moderation.changed` message reaches the player's server and
the proxy, so it applies at once.

### 4.3 Reports

* `/report <player> <reason>` creates a document in `reports` with the reporter, the reported, the
  server, the position, and the last 50 chat lines around them from the chat log.
* Online staff are told (messaging); reports are handled from a staff menu (claim, resolve, punish).
* Players can report at most 5 times per hour.

### 4.4 Staff tools

| Tool | What it does |
|---|---|
| `/history <player>` | punishments, reports, name history, linked accounts (§4.5) |
| `/inspect <player>` | opens the player's inventory and ender chest read-only: from the live session if they are on this server, else from their saved member document |
| `/vanish` | staff become invisible to players without the permission, and leave the tab list ([HUD §4.4](../hud/README.md#44-tab-list)) |
| `/ledger <player>` or `/ledger item <uuid>` | the economy ledger of a player or an item ([economy §4.5](../economy/README.md#45-the-ledger)) |
| duplicate reports | the queue of the duplicate job ([economy §4.11](../economy/README.md#411-duplicate-detection)) |
| `/restore <player>` | §4.6 |

### 4.5 Linked accounts and IPs

* At login, the proxy records the hash of the player's IP (salted SHA-256, the salt kept outside the
  database) in `ip_links { ipHash, player, last }`, kept 30 days (D6).
* `/history` shows other accounts seen with the same hash recently: alt detection without storing
  IPs.
* An **IP ban** stores the hash on the ban; logins whose hash matches an active IP ban are denied.

### 4.6 Snapshots and restoring

Restoring lost items must not break the one-writer rule (D3):

* **Snapshots:** when storage saves a member, it also writes, at most every 30 minutes and at every
  quit, a copy of the inventory sections to `snapshots { member, at, version, inventory }`, kept 14
  days.
* **Restoring** never overwrites a live session. Staff pick a snapshot (or single items from it) in a
  menu, and the items are sent to the player's **mailbox** ([economy §4.7](../economy/README.md#47-mailbox)),
  marked as a staff restore in the ledger. The player claims them.
* **Removing** items (a duplicate) from an offline player is done by a staff tool that **acquires the
  player's lease** like a server would ([storage §5.1](../storage/README.md#51-the-lease)), edits
  the saved data, saves and releases. If the player is online, the tool asks their server to do it
  through the session instead.

### 4.7 Chat filter

* A list of patterns in content (`content/chat_filter.json`), matched after normalising (case,
  accents, repeated letters, common character substitutions).
* Each pattern has an action: block the line (the sender sees it was blocked), or block and mute
  automatically for repeated matches.

### 4.8 Audit

Every staff action (punish, revoke, inspect, restore, remove, rank changes, vanish) writes a document
to `staff_actions { at, staff, action, target, details }`, never deleted (D4). Staff with the
permission can read it from a menu.

### 4.9 Privacy

Moderation collections are never read by the web API, and its database user has no access to them
(D5).

### 4.10 Cross-server staff tools

Players are spread over many instances; staff must reach them:

* `/goto <player>` sends the staff member to the player's instance and teleports them next to the
  player, in vanish ([servers §4.3](../servers/README.md#43-transfers)).
* `/spectate <player>` does the same and attaches the camera to the player (spectator mode), leaving
  no trace.
* `/freeze <player>` stops the player from moving, using commands or abilities, and opens a screen
  explaining that a staff member is checking; leaving while frozen is recorded and treated as refusing
  a check. Freezing works on the player's server through a message.
* All three require staff mode ([permissions §4.11](../permissions/README.md#411-staff-mode)) and are
  in the audit trail.

### 4.11 Anti-cheat signals

Detection is not a separate plugin: the systems that decide gameplay already see the evidence. They
report **signals**:

| Signal | Reported by |
|---|---|
| hit from too far, through walls, too many targets in a tick | combat ([stats §4.17](../stats/README.md#417-combat-log)) |
| a block broken faster than its computed time | breaking ([blocks §4.3](../blocks/README.md#43-breaking)) |
| movement faster than the player's speed allows, flying without permission | a movement check on `PlayerMoveEvent` |
| click rates beyond human limits, inventory actions while a menu should block them | menus |
| impossible ability timings | mechanics |

* `Signals.report(player, kind, weight, details)` adds to the player's **suspicion score** per kind,
  which decays over time. Each kind has thresholds: notify staff, then create an automatic
  punishment (§4.14) for kinds where the check is certain.
* The checks always **correct** the action first (the hit is cancelled, the player is put back), so a
  cheater gains nothing even before anyone looks.
* Signals over the notify threshold are written to `signals { player, kind, score, at, server,
  details }` (kept 30 days) and shown to online staff with a `/goto` link.

### 4.12 Evidence

* Each server keeps, per player, a ring buffer of the last 30 seconds of movement and combat (positions,
  rotations, hits, clicks) in memory.
* When a report is made (§4.3) or a signal reaches its notify threshold, the buffer is saved to
  `evidence { player, reason, at, frames }` (kept 30 days), so staff can replay what happened as a
  path of positions with the hits marked, in a staff menu or exported for a web viewer.
* Evidence is never shown to players and never served by the web API.

### 4.13 Name and skin screening

* At login, the name is checked against the filter ([§4.7](#47-chat-filter)). A flagged name is shown as
  `Player#1234` to others until staff review it; the player is told why. Reviews either clear the name
  or ban the account until the name is changed at Mojang.
* Players can report a skin; a reported skin, once confirmed by staff, is replaced for other players by
  the default skin (the player info sent to others carries no texture), recorded as a punishment of
  kind `skin`.

### 4.14 Automatic punishments

* The chat filter's repeated matches and certain anti-cheat signals create punishments with
  `by: "system"`, using the same reason ladders (§4.1).
* Automatic bans are limited to signals whose checks have no known false positives, and are reviewed:
  each one appears in a staff queue, and a staff member confirms or revokes it within 24 hours.
* Players see an appeal reference on every punishment (§4.15).

### 4.15 Appeals

Appeals are handled outside the game (§3), but their result is recorded:

* `/punish appeal <id> accepted|denied <note>` records the outcome on the punishment
  (`appeal: { status, by, at, note }`); an accepted appeal revokes it.
* `/history` shows appeal outcomes, and the staff statistics (§4.17) count punishments overturned on
  appeal, by issuer.

### 4.16 Alerts outside the game

Staff are not always online:

* Reports, high signals, automatic bans and staff actions of chosen kinds are posted to **webhooks**
  (a Discord channel), configured with `MODERATION_WEBHOOK_URL` and a list of kinds.
* Posts contain the player name, uuid, kind, server and a short reason, never IP data or chat lines of
  other players.
* Webhooks are sent by a background job with retries, so a slow webhook never slows a server.

### 4.17 Staff statistics

* `/staff stats [staff] [period]` shows reports handled, median time to handle a report, punishments
  issued by type, and the share overturned on appeal, from `reports`, `punishments` and
  `staff_actions`.
* These numbers help staff leads train and balance the team; they are visible only to ranks with
  `pyrocube.moderation.stats`.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| Punishments, reports, tools, filter, menus | `core:api` | `net.pyrocube.core.api.moderation` |
| Collections, snapshots, IP hashes | `core:internal` | `net.pyrocube.core.internal.moderation` |
| Ban checks at login, IP hashes, network kicks | `proxy-plugin` | |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Restoring by overwriting the player's data** | Races with a live session (D3). The mailbox delivers through the session. |
| **Storing IP addresses** | Personal data with legal weight; hashes are enough to match (D6). |
| **Bans checked only on game servers** | Banned players would still reach the network and load sessions. |
| **Free-form durations** | Inconsistent punishments between staff (D2). |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | The reasons and their ladders | the examples of §4.1 |
| Q2 | Snapshot retention | 14 days |

## 8. Testing plan

* A banned player is denied at the proxy with the id; a ban issued while they play disconnects them.
* A muted player cannot chat on any channel; the mute ends at `until`.
* `/inspect` of an offline player shows their saved inventory; nothing can be taken from it.
* A restore delivers items through the mailbox and the ledger records it.
* Removing an item from an offline player through the tool's lease does not conflict with a player
  joining at the same time (the join waits for the lease).
* Every action appears in `staff_actions`.
