# Permissions and ranks

**Status:** Draft, 2026-12-07. **Depends on:** [Storage](../storage/README.md),
[Messaging](../messaging/README.md) (changes reach online players). **Used by:** commands
everywhere, [items](../items/README.md) (creative trust), [regions](../regions/README.md) (bypass),
[HUD](../hud/README.md) and [social](../social/README.md) (rank prefixes),
[web API](../web-api/README.md) (key limits), [moderation](../moderation/README.md), the proxy
plugin. **Code:** api in `core:api`, package `net.pyrocube.core.api.permission`; storage of grants
in `core:internal`; a provider in `proxy-plugin` (not written yet).

## 1. Purpose

Minestom has no permission system. The network needs one for two things: **what a player may do**
(staff commands, creative mode, bypassing regions) and **who a player is** (ranks shown in chat and the
tab list, perks of supporters). This design defines permission nodes, ranks, grants with expiry, how
they are stored so staff and a web store can change them while the player is online, and how every
server and the proxy check them.

## 2. Requirements

| # | Requirement |
|---|---|
| P1 | One set of permissions for the whole network: game servers and the proxy agree. |
| P2 | Staff (and a web store) can change a player's ranks while the player is online anywhere, without losing the change. |
| P3 | Ranks and grants can expire (a 30-day supporter rank). |
| P4 | A check is a memory lookup, never a database call. |
| P5 | Commands a player may not use are not shown to them (not in tab completion). |
| P6 | Every change says who made it and why. |

## 3. Non-goals

* **The web store** itself. It writes grants through the same collection (§4.3).
* **Per-world or per-region permissions.** Region rules are flags ([regions](../regions/README.md));
  permissions are network-wide, with an optional game context (§4.2).
* **Punishments** (bans, mutes): [moderation](../moderation/README.md).

## 4. Design

### 4.1 Nodes

* A node is a dotted string: `pyrocube.command.give`, `pyrocube.creative.custom_items`,
  `pyrocube.region.bypass`.
* `pyrocube.command.*` grants every node under `pyrocube.command`. `*` grants everything (owners).
* A node can be **negated** (`-pyrocube.command.fly`): a negation beats any grant of the same node or
  a wildcard containing it.
* Every system documents its nodes next to its commands. A node nobody checks does nothing.

### 4.2 Ranks

Ranks are content, shared by the whole network, in `core:api`'s `content/ranks.json`:

```json
[
  { "id": "pyrocube:member",    "name": "Member",    "weight": 0,   "prefix": {"text": ""},                          "color": "gray",  "permissions": ["pyrocube.command.play", "pyrocube.command.party.*"] },
  { "id": "pyrocube:supporter", "name": "Supporter", "weight": 10,  "prefix": {"text": "[SUPPORTER] ", "color": "green"}, "color": "green", "inherits": ["pyrocube:member"], "permissions": ["pyrocube.perk.profile_slots.6"] },
  { "id": "pyrocube:helper",    "name": "Helper",    "weight": 50,  "prefix": {"text": "[HELPER] ", "color": "blue"},     "color": "blue",  "inherits": ["pyrocube:member"], "staff": true, "permissions": ["pyrocube.moderation.mute", "pyrocube.moderation.history"] },
  { "id": "pyrocube:moderator", "name": "Moderator", "weight": 60,  "inherits": ["pyrocube:helper"], "staff": true, "permissions": ["pyrocube.moderation.*", "pyrocube.vanish"] },
  { "id": "pyrocube:admin",     "name": "Admin",     "weight": 90,  "inherits": ["pyrocube:moderator"], "staff": true, "permissions": ["pyrocube.*"] }
]
```

* A rank has a name, a **weight** (higher shows first in the tab list and wins as the displayed
  rank), a prefix and colour for chat, tab list and name tags, `staff` (sees staff chat, can be
  vanished), inherited ranks and its nodes.
* A node can be limited to a game: `alpha:pyrocube.command.island.admin` applies only on alpha
  servers.
* Every player has `pyrocube:member`, without a grant.

### 4.3 Grants

Grants are stored **outside** the player's session data, in their own collection `grants`:

```
{
  _id: ObjectId,
  player: "069a79f4-…",
  rank: "pyrocube:supporter",          // or node: "pyrocube.command.fly", value: true
  until: ISODate("2027-01-06T00:00:00Z"),   // null: permanent
  by: "store" | "<staff uuid>",
  reason: "Purchase #48213",
  created: ISODate(…),
  revoked: null | { by, at, reason }
}
```

**Why not a section of the player's data:** sections are written only by the server holding the
player's lease, from its in-memory copy ([storage §5.1](../storage/README.md#51-the-lease)). A staff
member on another server, or the web store, would have to write the player's data without the lease,
and the next save of the session would overwrite the change (P2). A separate collection is written
directly by whoever grants, and read by the session. The same rule applies to every piece of data that
is changed from outside the player's session: it lives in its own collection, not in a section.

### 4.4 Effective permissions

When a player joins (in the configuration phase, with the session), the server loads their active
grants and computes:

* the set of ranks (granted, plus member, plus inherited);
* the **displayed rank**: the one with the highest weight;
* the **effective nodes**: every node of every rank, plus personal grants, minus negations, filtered
  by the server's game.

`Permissions.has(player, node)` checks the effective nodes in memory (P4). The console has every
permission.

**Changes while online:** whoever writes a grant publishes `permissions.changed {player}`
([messaging](../messaging/README.md)). The server holding the player reloads their grants and
recomputes; the HUD and the command tree update. Expiries are checked every minute for online players
(P3).

### 4.5 Commands

* Every part of every command has a node, and the [command system](../commands/README.md) makes a part
  available to a player only if they hold it, besides having a player executor
  ([commands §4.3](../commands/README.md#43-availability-the-tree-each-sender-sees)). Minestom sends each player
  only what is available to them, so tab completion shows only what they may use (P5).
* After a change, the player's command tree is sent again.

### 4.6 The proxy

The Velocity plugin provides a `PermissionProvider` (on `PermissionsSetupEvent`) that answers from the
same grants and ranks, so proxy commands (`/server`, staff chat, `/send`) follow the same rules (P1).
It caches a player's nodes for the connection and listens to `permissions.changed`.

### 4.7 Managing

* Commands: `/rank grant <player> <rank> [duration] <reason>`, `/rank revoke`, `/perm grant`,
  `/rank info <player>`; a staff menu shows the same.
* Every grant and revoke is a document with `by` and `reason`, never deleted (P6). Revoking sets
  `revoked`.
* The web store calls an internal endpoint or writes grants with its own database user that can only
  insert into `grants` and publish the change.

### 4.8 Tracks

A **track** is an ordered list of ranks a player moves along: `staff: [helper, moderator, admin]`,
`supporter: [supporter, supporter_plus]`.

* Tracks are content, in `content/ranks.json` next to the ranks.
* `/rank promote <player> <track>` and `/rank demote` move a player one step: the grant of the
  current rank is revoked and the next one granted, in one operation, with the reason.
* Promoting needs `pyrocube.rank.promote.<track>`, and nobody can promote to a rank whose weight is
  equal to or above their own. An admin cannot accidentally create another owner.

### 4.9 Numeric limits

Some perks are numbers: profile slots, auction listings, island visitors, wardrobe slots.

```java
int slots = Permissions.limit(player, "pyrocube.perk.profile_slots", 2);   // the highest .<n> the player has, or 2
```

* A limit node ends with a number: `pyrocube.perk.profile_slots.6`. `limit` returns the **highest**
  number among the player's effective nodes with that prefix, or the default.
* Wildcards do not give limits (`pyrocube.*` does not mean infinite slots); limits are granted
  explicitly.
* Systems document their limits with their nodes, and the rank file sets them per rank.

### 4.10 Rank perks and cosmetics

Ranks can offer choices, saved per player in the account section `pyrocube:cosmetics`:

| Perk | Choice |
|---|---|
| prefix colour | a colour among those the rank allows (`[SUPPORTER+]` with a chosen `+` colour) |
| chat colour | for ranks that allow it |
| join message | announced in the lobby, from a list |
| particle trail, arrow trail | from unlocked cosmetics |

* A choice is checked against the player's ranks when it is **used**, not only when it is chosen: a
  rank that expires stops its cosmetics at once, without rewriting the section.
* The HUD and chat read the choices with the rank, so prefixes and name tags change everywhere
  together.

### 4.11 Staff mode

Powerful nodes are dangerous when held all the time: a stray click in creative, a command typed in
the wrong chat.

* Ranks can mark nodes as **staff-mode only**. They are effective only after `/staff on`, which
  is logged in `staff_actions` with the reason given.
* Staff mode turns on vanish by default, a sidebar line "STAFF MODE" and a different name colour, so
  it is never forgotten. It ends with `/staff off`, at logout, and after 2 hours.
* Moderation tools ([moderation](../moderation/README.md)) require staff mode, except chat moderation
  (mutes, reading reports), which helpers do while playing.

### 4.12 Diagnosing

* `/perm check <player> <node>` answers yes or no **and why**: which grant, rank, inheritance or
  negation decided it, and whether a game context applied.
* `/perm tree <player>` lists the effective nodes with their source, for support questions like "why
  can this helper fly".
* Both work for offline players, from their grants.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Permissions`, `Rank`, nodes, command conditions | `core:api` | `net.pyrocube.core.api.permission` |
| Loading grants, the `grants` collection | `core:internal` | `net.pyrocube.core.internal.permission` |
| Ranks | `core:api` resources | `content/ranks.json` |
| `PermissionProvider` for Velocity | `proxy-plugin` | |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **LuckPerms** | A large plugin built for Bukkit-style platforms and its own storage; we would still need ranks in our HUD, chat and web API. Our needs are small: ranks with inheritance, nodes, expiries. |
| **Ranks in the player's account section** | Lost when a session saves over an outside change (§4.3, P2). |
| **Checking the database on every permission check** | A query per command and per region check (P4). |
| **Ranks in the database, editable in game** | Ranks change rarely and deserve review; as content they are versioned with the code. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | The rank list and their perks | the example of §4.2, adjusted with the game design |
| Q2 | Is two-factor confirmation needed for staff (a code on login)? | not in this version; staff accounts are protected by Mojang accounts |

## 8. Testing plan

* Inheritance, wildcards and negations give the expected effective nodes; a game-limited node applies
  only on that game.
* A grant written while the player is online elsewhere applies after the change message, and is not
  undone by the next save.
* An expired grant stops applying within a minute, without a restart.
* A player without a command's node does not see it in tab completion and cannot run it.
* The proxy provider answers like the game servers.
