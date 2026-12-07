# Network messaging

**Status:** Draft, 2026-12-07. **Depends on:** [Storage](../storage/README.md) (MongoDB, presence).
**Used by:** [social](../social/README.md) (chat, friends, parties), [servers](../servers/README.md)
(transfers), [permissions](../permissions/README.md) (changes), [economy](../economy/README.md)
(auction notifications, shared data), [moderation](../moderation/README.md) (kicks, mutes, staff
alerts), [islands](../islands/README.md) (where an island is). **Code:** api in `core:api`, package
`net.pyrocube.core.api.message`; the MongoDB transport in `core:internal`; a reader in
`proxy-plugin` (not written yet).

## 1. Purpose

Servers need to tell each other things: "message for player X", "player Y's rank changed", "send
player Z to alpha-3", "the co-op bank changed, read it again", "a moderator is needed". This design
defines a small messaging layer: channels with typed payloads, delivery to a server, a game, a player
or everyone, request and reply, and **presence** (which server a player is on). It uses MongoDB, which
the network already runs, instead of adding a message broker.

## 2. Requirements

| # | Requirement |
|---|---|
| N1 | A message reaches the servers it is for in well under a second. |
| N2 | Targets: one server, every server of a game, the server a player is on, everyone, the proxies. |
| N3 | Payloads are typed and versioned like any other data. |
| N4 | Nothing important depends on a message arriving: messages are notifications, the truth is in storage. |
| N5 | A server that reconnects to the database does not lose the messages sent in between, within a few minutes. |
| N6 | No new infrastructure if MongoDB can do it. |

## 3. Non-goals

* **Guaranteed delivery and exactly-once processing.** Durable things (money, items, grants) are
  written to storage; a message only says "look again" (N4).
* **High-volume streams** (every movement of every player). Messaging is for events, a few hundred per
  second at most.

## 4. Design

### 4.1 Transport

Messages are documents in the `messages` collection, read by every server through a **change
stream**:

```
{
  _id: ObjectId,
  channel: "pyrocube:chat",
  to: { kind: "game", value: "alpha" },   // server, game, player-server, all, proxies
  from: "alpha-2",
  at: ISODate(…),
  payload: { … },                             // encoded by the channel's codec
  expires: ISODate(…)                         // TTL index: removed after 5 minutes
}
```

* Each server opens **one** change stream on `messages`, filtered on the database side to the
  documents addressed to it: its server id, its game, `all`, and `proxies` for proxies (N2).
* Change streams need a replica set, which storage already requires.
* **Resuming:** the server keeps the resume token of the last message it handled. After a
  disconnection it resumes from there, so nothing sent in the last few minutes is missed (N5). After a
  long outage (the token is too old), it starts from now and logs a warning.
* **Latency:** a message is visible to change streams once it is committed to a majority of the
  replica set: tens of milliseconds on a healthy cluster (N1).
* **Cleanup:** a TTL index on `expires` removes messages after 5 minutes.

### 4.2 Channels

```java
/** A kind of message, with its payload's codec. Registered in Messages.CHANNELS. */
public record Channel<T>(Key key, Codec<T> codec) implements Keyed {}

public static final Channel<ChatLine> CHAT = Messages.CHANNELS.register(
        new Channel<>(Key.key("pyrocube", "chat"), ChatLine.CODEC));

Messages.publish(CHAT, Target.game("alpha"), line);
Messages.subscribe(CHAT, line -> …);          // runs on a virtual thread; hop to the tick thread to touch players
```

* Payloads are encoded with Minestom codecs and the BSON transcoder of storage (N3).
* A message on a channel the server does not know is ignored.
* Handlers run off the tick thread. To touch a player or a world they schedule work on the right
  tick thread.

### 4.3 Targets

| Target | Delivered to |
|---|---|
| `Target.server(id)` | that server |
| `Target.game(game)` | every server of the game |
| `Target.player(uuid)` | the server the player is on, from presence (§4.5); nothing if offline |
| `Target.all()` | every server and proxy |
| `Target.proxies()` | the proxies |

`Target.player` is resolved by the sender when publishing; if the player moves in between, the message
is lost, which is acceptable for notifications (N4).

### 4.4 Request and reply

`Messages.request(channel, target, payload, timeout)` publishes with a correlation id and returns a
future completed by the first reply on the reply channel, or failed after the timeout. Used for
questions like "which server hosts island X?" when the answer is not in storage.

### 4.5 Presence

Where a player is comes from the session: when a server acquires a player's lease it also sets
`players.online = { server, game, since }`, and clears it when it releases the lease
([storage §5.1](../storage/README.md#51-the-lease)). An expired lease means offline.

* `Presence.of(uuid)` reads it (cached for 5 seconds).
* Friends lists and `Target.player` use it.
* Players in the middle of switching servers are briefly shown on the old one, which is acceptable.

### 4.6 The proxy

The Velocity plugin uses the MongoDB driver and one change stream, filtered on `proxies` and `all`. It
handles the few channels addressed to proxies (transfers, network kicks, staff broadcasts) by reading
their payload documents directly: the proxy does not depend on `core:api` or Minestom. These payloads
are documented with their channels, and contract tests check both sides.

### 4.7 Local delivery

A message whose target includes the sending server (a game-wide message from one of its instances)
is delivered **in process at once** to the local subscribers, and skipped when the change stream
brings it back (the server recognises its own `from` and message id). Local players see a broadcast
immediately instead of after a round trip to the database.

### 4.8 Announcements

* **Broadcasts:** `/broadcast <target> <message>` by staff, to a game or everyone, shown in chat with
  a sound and optionally as a title.
* **Rotating tips:** `content/announcements.json` lists messages per game with an interval; each
  server shows the next one every 10 minutes to its players. Entries can require a feature flag
  ([registry §4.12](../registry/README.md#412-feature-flags)) for event announcements.
* **Restart warnings** are announcements sent by the restart schedule
  ([servers §4.10](../servers/README.md#410-scheduled-restarts)), together with the HUD countdown.

### 4.9 Network events

Some happenings are interesting to the whole game, not only the server where they happen: a
legendary drop, a world boss spawning, a player reaching the maximum level, an event starting.

* They are published on one channel, `pyrocube:network_event`, with a kind, a text and an optional
  item or location, to the game or everyone.
* Each server shows them to its players according to their settings (a player can mute rare-drop
  announcements), and the HUD adds a toast for the important kinds.
* Rate limit: at most one announcement per kind per 10 seconds per game, so a lucky streak does not
  spam everyone.

### 4.10 Limits

* A payload is at most **16 KB**. Larger data (an inventory) is stored in its collection and the
  message carries its id.
* Each channel declares a rate per server (chat: 200/s, network events: 5/s). A server over the rate
  drops new messages of that channel and logs it, so a bug in one system cannot flood the database.
* Request and reply calls (§4.4) have a maximum timeout of 10 seconds; nothing waits longer on
  messaging.

### 4.11 Observability

* **Metrics** per channel: published, received, dropped by the rate limit, decode failures, and
  latency (receive time minus `at`), on each server's metrics endpoint
  ([servers §4.13](../servers/README.md#413-health-and-metrics)).
* `/msgdebug <channel>` (staff, development) prints messages of a channel as they arrive on this
  server, decoded, for a few minutes.
* A resume gap (§4.1: the resume token was too old) is logged as an error and counted, because it
  means messages were missed.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Messages`, `Channel`, `Target`, `Presence` | `core:api` | `net.pyrocube.core.api.message` |
| The change stream, publishing, resume tokens | `core:internal` | `net.pyrocube.core.internal.message` |
| The proxy reader | `proxy-plugin` | |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Valkey (or Redis) pub/sub** | The usual choice, and faster. Valkey now runs as storage's cache ([storage §5.12](../storage/README.md#512-cache-in-valkey)), so it would not be a new service; but pub/sub forgets what is sent while a server is disconnected, which change streams resume, and the cache is allowed to be lost. If messaging grows past what change streams handle, the `Messages` api can move to Valkey without changing callers. |
| **Velocity plugin messaging** | Messages travel over a player's connection: a server with no players cannot receive anything. |
| **A message queue (RabbitMQ, Kafka)** | Durable delivery the design does not need (N4), and more infrastructure (N6). |
| **Polling a collection** | Slower and more load than a change stream. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | At what volume do we move to Valkey? | when change stream latency on the 95th percentile passes 200 ms |

## 8. Testing plan

* Targeting: a message to a game reaches every server of that game and no other; to a player, only
  their server.
* Resume: messages sent while a server's connection is down are received after it reconnects.
* Unknown channels are ignored; a payload that fails to decode is logged and dropped.
* Request and reply: a reply completes the future; no reply fails it after the timeout.
* Presence: set on join, cleared on leave, offline after a crash once the lease expires.
