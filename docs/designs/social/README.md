# Social: chat, friends and parties

**Status:** Draft, 2026-12-07. **Depends on:** [Messaging](../messaging/README.md),
[Permissions](../permissions/README.md) (rank prefixes), [Moderation](../moderation/README.md)
(mutes, filter, chat log), [Servers](../servers/README.md) (party warps),
[Menus](../menus/README.md). **Code:** api in `core:api`, package `net.pyrocube.core.api.social`;
collections in `core:internal` (not written yet).

## 1. Purpose

Players talk to each other and play together across the network. This design covers **chat** (its
channels, formatting, cross-server delivery and filtering), **private messages**, **friends** (with
online status), **parties** (groups that move together) **co-op invitations** and **guilds**.

## 2. Requirements

| # | Requirement |
|---|---|
| L1 | Chat channels: local (the instance), party, co-op, staff, private messages; each reaches exactly its audience, on any server. |
| L2 | Every line passes the same checks: mute, rate, filter. |
| L3 | Friends and parties work across servers, and survive server switches. |
| L4 | Data changed by two players at once (a friendship) is never lost by a session save. |
| L5 | Players control who can message, invite or add them, and can ignore players. |
| L6 | Chat is logged for reports, for a limited time. |

## 3. Non-goals

* **Voice chat**, **global chat across every server** (not planned: chat local to the instance keeps
  conversations among players who can see each other, and moderation is simpler).

## 4. Design

### 4.1 Chat

| Channel | Command | Audience | Delivery |
|---|---|---|---|
| `local` (default) | none | players on the same instance | directly |
| `party` | `/pc`, `/chat party` | members of the player's party | messaging, `Target.player` per member's server |
| `coop` | `/cc`, `/chat coop` | members of the player's profile | messaging |
| `staff` | `/sc` | online staff | messaging to `all`, shown only to staff |
| private | `/msg <player>`, `/r` | one player | messaging, `Target.player` |

* `PlayerChatEvent` is cancelled and replaced by our pipeline:
  1. checks (L2): active mute ([moderation](../moderation/README.md)), rate (one line per second,
     bursts of three), repeated identical lines, the word filter;
  2. formatting: `[rank prefix][name][level]: message`, with the rank colour; links not clickable;
  3. delivery to the channel's audience, minus players who ignore the sender;
  4. the line is added to the chat log.
* Lines are sent as **system messages** built by the server. Chat signing does not apply, and the
  client shows them whatever its chat-signing settings.
* **Chat log:** `chat_log` collection `{ at, server, channel, from, to?, text }` with a TTL of 30 days
  (L6), written in batches. Reports attach the lines around them.

### 4.2 Friends

Friendships are changed by two players who may be on different servers, so they are **not** in either
player's session data (L4, the same rule as [permissions §4.3](../permissions/README.md#43-grants)):

```
friends   { _id: "<smaller uuid>:<larger uuid>", a, b, since }
requests  { _id, from, to, kind: "friend" | "party" | "coop", at, expires }   (TTL)
```

* `/friend add <name>` creates a request (expires after 5 minutes) and notifies the target if online.
  Accepting inserts the friendship; both are told.
* The friends menu lists friends with their presence: online and on which game, or last seen
  ([messaging §4.5](../messaging/README.md#45-presence)).
* "Friend joined" notifications are sent when a player joins, to their online friends who enabled
  them.
* At most 200 friends.

### 4.3 Parties

* A party is a document in `parties`: `{ _id, leader, members, created, heartbeat }`, held by the
  leader's server, which renews `heartbeat`; it disbands when the leader has been offline for 5
  minutes, or by command.
* `/party invite`, `/party accept`, `/party leave`, `/party kick`, `/party disband`,
  `/party transfer`; invitations are `requests` with kind `party`.
* **Warp:** `/party warp` sends every member to the leader's instance
  (`Destination.server(...)`, [servers §4.3](../servers/README.md#43-transfers)). When the leader
  joins a game, members are offered to follow.
* Maximum 8 members. Party chat (§4.1).

### 4.4 Co-op invitations

In games whose profiles can have several members ([storage §4.6](../storage/README.md#46-profiles-creating-selecting-deleting)),
`/coop invite <player>` creates a `requests` entry of kind `coop`. It is refused if the profile's mode
has the restriction `pyrocube:no_coop`, or `pyrocube:coop_same_mode` and the invited player's profile
would have another mode ([storage §4.8](../storage/README.md#48-profile-modes)). The invited player gets a
confirmation dialog that states what joining means (a new profile shared with the inviter). Accepting
adds them to the profile ([storage §4.6](../storage/README.md#46-profiles-creating-selecting-deleting)).

### 4.5 Privacy settings and ignoring

An account section `pyrocube:social` (written only by the player's own session, so it is safe as a
section):

```
{ messages: "everyone" | "friends" | "nobody",
  friendRequests: "everyone" | "nobody",
  partyInvites: "everyone" | "friends" | "nobody",
  joinNotifications: true,
  ignored: ["853c80ef-…"] }
```

Ignored players' lines, messages and requests are not shown, and the sender is not told (L5). Staff
messages are never ignored.

### 4.6 Guilds

Guilds are long-lived groups of players across games, larger than parties.

```
guilds {
  _id, name: "Pyro Knights", nameLower, tag: "PK", tagColor: "gold",
  owner: "069a…",
  members: [ { player, role: "officer", joined: ISODate(…), xp: 12500 } ],
  roles: { officer: { weight: 50, permissions: ["invite", "kick", "chat_mute", "edit_motd"] },
           member:  { weight: 0,  permissions: [] } },
  level: 12, xp: 845000,
  motd: "Guild event Saturday!", description: "…", public: true,
  created, schema: 1
}
```

* **Writes** are atomic operations on the guild document (filtered on the acting member's role
  permission), from any server; a `guild.changed` message refreshes online members' cached copy. A
  guild is never part of a session.
* **Membership:** invitations are `requests` of kind `guild`; a player is in at most one guild;
  maximum 125 members. The owner can transfer ownership; a guild with no members is deleted.
* **Guild chat** is a channel (`/gc`, §4.1) to every online member, and officer chat (`/oc`) to roles
  with `officer_chat`.
* **Tags** show in chat and, if the player chooses, in their name tag
  ([HUD §4.7](../hud/README.md#47-name-tags)).
* **Guild XP:** a share of members' skill XP ([skills §4.9](../skills/README.md#49-xp-boosts)) is added
  to the guild with `$inc`, capped per member per day so one player cannot carry a guild. Levels unlock
  perks: more members, a guild bank, small persistent buffs for members
  ([stats §4.14](../stats/README.md#414-persistent-buffs)).
* **Guild bank** (from level 10): money only, in the game's bankable currencies, deposits by anyone, withdrawals by roles with
  `bank_withdraw`, every movement in the ledger. It is shared data with atomic operations, like a
  co-op bank ([economy §4.3](../economy/README.md#43-the-bank)).
* Guild names and tags pass the chat filter and are unique (case-insensitive index on `nameLower`).
* Guilds are public in the web API ([web API: guilds](../web-api/README.md#guilds)).

### 4.7 Showing items in chat

Typing `[item]` in a chat line replaces it with the name of the held item, coloured by rarity, with
the full item as hover tooltip.

* The server builds the component from the item in the player's hand at the moment the line is
  sent; the client cannot choose what is shown.
* `[armor]` and `[pet]` work the same way for the worn armour and the active pet.
* At most one per line and one per 10 seconds, so tooltips cannot be used to flood.

### 4.8 Mentions and emotes

* **Mentions:** a word matching an online player's name in a line they receive is highlighted, and
  they hear a ping (setting `chatPings`). Staff can mention `@here` in staff chat.
* **Emotes:** `:heart:`, `:star:`, `<3`, `o/` are replaced by glyphs of the pack's font, for ranks with
  the emote perk ([permissions §4.10](../permissions/README.md#410-rank-perks-and-cosmetics)). The
  replacement happens after the filter, so emotes cannot hide words.

### 4.9 Offline messages

Friends can leave a short message for an offline friend:

* `/msg <friend> <text>` to an offline friend asks "Leave a message?"; confirmed messages are stored in
  `inbox { to, from, text, at }` (at most 20 per recipient, kept 30 days, filtered like chat).
* At join, the player is told "You have 3 messages" and reads them with `/inbox`; reading deletes them.
* Only friends can leave messages, and ignoring a player removes theirs.

### 4.10 Party finder

Players looking for a group for a run ([servers §4.11](../servers/README.md#411-runs)) or a boss:

* A party leader lists the party with `/pf list <activity> [note]` and requirements (minimum level,
  a stat); listings are documents in `party_listings`, expiring after 30 minutes or when the party is
  full.
* `/pf` opens a menu of listings for the player's game, with the requirements they meet in green.
  Joining sends a request the leader accepts with one click, or joins at once if the listing is
  "open".

### 4.11 Best friends

* Friends can be marked **best friends** (at most 20). Join notifications can be limited to best
  friends, and best friends are listed first.
* A private **note** per friend ("met at the spider event") is kept in the account section
  `pyrocube:social`, visible only to the player.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| Chat pipeline, channels, friends, parties, settings, menus | `core:api` | `net.pyrocube.core.api.social` |
| `friends`, `requests`, `parties`, `chat_log` | `core:internal` | `net.pyrocube.core.internal.social` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Friends in each player's account section** | Two sessions on two servers would overwrite each other's copy (L4). |
| **Parties only in memory on the leader's server** | Lost when the leader switches server, which is exactly when parties matter. |
| **Network-wide public chat** | Large audiences make moderation harder; local chat keeps conversations with the people around. |
| **Player-signed chat messages** | Server-side formatting and filtering need system messages; signed messages cannot be changed. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Maximum guild size | 125 members (§4.6) |
| Q2 | Party size | 8 |

## 8. Testing plan

* Each channel reaches exactly its audience across two servers; ignored senders are hidden.
* A muted player cannot send to any channel; the rate limit and the filter block as configured.
* Two players adding each other at the same time on two servers end with one friendship; saving their
  sessions does not remove it.
* A party survives the leader switching servers, and disbands 5 minutes after the leader leaves.
* Party warp moves every member to the leader's instance.
