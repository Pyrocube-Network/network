# Servers: discovery, transfers and jobs

**Status:** Draft, 2026-12-07. **Depends on:** [Storage](../storage/README.md),
[Messaging](../messaging/README.md). **Used by:** the proxy plugin, [islands](../islands/README.md)
(routing to the instance that hosts an island), [social](../social/README.md) (party warps), every
design that needs a job to run on exactly one server. **Code:** api in `core:api`, package
`net.pyrocube.core.api.server`; registration in `core:internal`; routing in `proxy-plugin` (not written
yet).

## 1. Purpose

A game runs on several instances (`skyblock-1`, `skyblock-2`, ...) that start and stop with deploys
and load. The proxy must know which instances exist and which can take players; game servers must be
able to send a player to a game, to a particular instance, or to wherever their island is; deploys
must move players off an instance without kicking them. Some work must run on exactly one server of
the network (finding duplicated items, computing leaderboards). This design covers all of it.

## 2. Requirements

| # | Requirement |
|---|---|
| D1 | The proxy discovers instances by itself: no proxy configuration change when an instance starts or stops. |
| D2 | Players go to a ready instance with room, and never to one that is starting, draining or dead. |
| D3 | A transfer can target a game, an instance, or another player's or an island's instance. |
| D4 | Deploys drain instances: no new players, existing ones moved before the stop. |
| D5 | Game servers accept connections only from the proxy. |
| D6 | A background job runs on exactly one server at a time, and moves to another if that one dies. |

## 3. Non-goals

* **Starting and stopping instances** (autoscaling, containers). The orchestrator (Docker, Kubernetes,
  a panel) does that; this design tells it what is needed.
* **Load balancing between several proxies.** A DNS or TCP load balancer in front of the proxies does
  it.

## 4. Design

### 4.1 The server list

Every server writes itself into the `servers` collection when it starts and every 5 seconds:

```
{
  _id: "skyblock-2",                       // SERVER_ID
  game: "skyblock",                        // "lobby" for lobbies
  address: "10.0.3.12:25566",              // reachable by the proxies
  state: "ready",                          // starting, ready, draining, stopping
  players: 87, max: 150,
  islands: 64, maxIslands: 300,            // for games with islands
  version: "2026.12.07-1",                 // the build
  startedAt: ISODate(…),
  heartbeat: ISODate(…)
}
```

* An instance whose `heartbeat` is older than 15 seconds is considered dead.
* `SERVER_HOST`, `SERVER_PORT` and `SERVER_ADDRESS` (the address the proxy uses, when different from
  where it listens) configure it. `MAX_PLAYERS` sets `max`.

### 4.2 The proxy

The proxy plugin watches `servers` (a change stream, and a full read every 10 seconds as a safety
net):

* a new `ready` instance is registered with Velocity (`registerServer`); a dead or `stopping` one is
  unregistered (D1);
* **initial server** (`PlayerChooseInitialServerEvent`): the `ready` lobby with the fewest players;
* **kicked from a server** (`KickedFromServerEvent`): redirected to a lobby with the reason, unless the
  kick is a ban or a network kick;
* **server list ping**: the total of `players` of live instances, and the network's message of the
  day.

### 4.3 Transfers

Game servers ask the proxy to move players, through messaging:

```java
Servers.send(player, Destination.game("skyblock"));          // a ready instance of the game
Servers.send(player, Destination.server("skyblock-3"));      // that instance
Servers.send(player, Destination.withPlayer(friendUuid));    // where a friend is
Servers.send(player, Destination.island(profileId));         // where the island is, or one that can load it
```

* `game`: the proxy picks the `ready` instance with room and the fewest players (D2), preferring the
  newest `version` during a deploy.
* `island`: the islands system resolves it first: the instance holding the island's lease, or, if
  none, the `ready` instance with the most room for islands ([islands §4.3](../islands/README.md#43-hosting)).
* The proxy connects the player (`createConnectionRequest(...).connect()`), and tells them if it
  fails. The storage lease makes the target wait for the source's save
  ([storage §5.2](../storage/README.md#52-joining)).
* Commands: `/play <game>`, `/lobby`, `/visit <player>` (islands), and for staff `/server <id>` and
  `/send <player> <destination>`.

### 4.4 Draining and stopping

* **Draining** (a deploy, or `drain` typed in the console): the instance sets `state: draining`, so it
  gets no new players. Players are told, and moved to another instance of the game within a few
  minutes, in small groups, or when they next change world. Islands are saved and unloaded as their
  players leave. When empty, it stops.
* **Stopping** (`stop`, SIGTERM): `state: stopping`; players are sent to another instance of the game
  (or a lobby) and the server waits up to 10 seconds for them to leave; then sessions are saved, worlds
  and islands closed, and the document removed.
* A deploy is therefore: start the new instances, wait until `ready`, drain the old ones (D4).

### 4.5 Only the proxy may connect

Game servers use Velocity's modern forwarding with `VELOCITY_SECRET`, so a connection that does not
come through the proxy is refused, and they listen only on the private network (D5). This is what
`PyroServer` already does when the secret is set.

### 4.6 Background jobs

Some work must run on one server of the network at a time (D6): the duplicate-item scan, leaderboards,
removing deleted profiles after their retention, cleaning retired resources and unused island files.

```java
Jobs.every(Duration.ofMinutes(10), "pyrocube:leaderboards", Leaderboards::compute);
```

* Each job has a document in `jobs` with a **lease**, like a player's: `{ _id, server, until,
  lastRun, lastResult }`. Every server that declares the job tries to take the lease when it is free or
  expired; the holder runs the job at its interval and renews the lease while it runs.
* If the holder dies, the lease expires and another server takes it.
* Jobs run on virtual threads, never on tick threads, and record their last result for staff.

### 4.7 Maintenance mode

* A feature flag per game or for the whole network: `maintenance:skyblock`, `maintenance:network`
  ([registry §4.12](../registry/README.md#412-feature-flags)), with an optional end time and message.
* During maintenance, the proxy refuses to send players without `pyrocube.maintenance.bypass` to that
  game (or lets them stay in the lobby), and the server list shows "Maintenance" in the message of the
  day.
* Turning it on asks the game's instances to send their players to the lobby, with the message.
* Staff and testers keep playing, so a fix can be checked before opening again.

### 4.8 Queues

When every instance of a game is full, players wait in a **queue** instead of getting an error.

* Queues live in the proxy plugin's memory, one per game. A player who asks for a full game is put in
  the queue and stays where they are (usually a lobby), with their position on the action bar.
* Each second, the proxy sends the first players to instances that have room.
* **Priority:** the queue is ordered by rank weight, then by time joined, so supporters wait less. A
  player who leaves the queue (or the network) for more than 2 minutes loses their place.
* With several proxies, each proxy queues its own players; instances are shared, so all queues drain
  at the same rate.

### 4.9 Limbo

If no lobby is ready (a whole-network restart, a crashed lobby fleet), players are not disconnected:

* A **limbo** server is a tiny Minestom process with a void world, no storage and no content, that
  accepts players and shows "Reconnecting you...".
* The proxy sends players there when a kick has no other destination, and moves them back to a lobby
  as soon as one is ready.
* Limbo never loads player data, so it works even when MongoDB is down.

### 4.10 Scheduled restarts

Long-running JVMs collect memory fragmentation and leaked state. Instances restart on a schedule:

* Each instance restarts once every 24 hours, at a time spread across instances so that at most a
  quarter of a game is restarting at once.
* 5 minutes before, players get a HUD countdown ([HUD §4.10](../hud/README.md#410-countdowns)) and
  messages; the instance drains (§4.4), moving them to other instances.
* The orchestrator starts a replacement first, so capacity never drops.

### 4.11 Runs

Dungeons, minigames and boss raids are **runs**: a short-lived world for a group of players, created
from a template and thrown away when done.

```java
Run run = Runs.create(RunTemplate.of("pyrocube:spider_dungeon"), party);   // on an instance with room
run.onFinish(result -> rewards(result));
```

* A run is a Minestom instance on a game server, loaded from a PUMP template **into memory** and
  never saved; many runs share one server.
* Instances report their free run capacity in the server list; the party is sent to the instance with
  the most room ([servers §4.3](#43-transfers)), together.
* A run has a time limit, a result (completed, failed, abandoned) and a score; leaving early forfeits
  rewards. Players disconnected during a run can rejoin it within 2 minutes.
* Run results (time, score, members) go to the `runs` collection for leaderboards and the web API.

### 4.12 Scaling hints

The orchestrator decides how many instances run; the network tells it what it needs:

* A job ([§4.6](#46-background-jobs)) writes `scaling { _id: game, players, capacity, desired,
  at }` every minute: `desired` keeps 30 % free capacity, never below 2 instances per game.
* The orchestrator (a small script for Docker Compose, an autoscaler for Kubernetes) reads it and
  starts or drains instances. The network never starts processes itself.

### 4.13 Health and metrics

Every server listens on a private port (`METRICS_PORT`) with:

* `/health`: `200` when ready, `503` while starting or draining. Orchestrators use it to route and
  restart.
* `/metrics` in Prometheus format: tick time (median and maximum per instance), players, instances,
  chunks loaded, entities, memory, garbage collection, and the metrics of storage
  ([storage §5.11](../storage/README.md#511-metrics)), messaging and machines.
* A server whose tick time stays above 50 ms for a minute marks itself degraded in the server list,
  so the proxy stops sending it new players until it recovers.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Servers`, `Destination`, `Jobs` | `core:api` | `net.pyrocube.core.api.server` |
| The `servers` document, heartbeats, draining, the job leases | `core:internal` | `net.pyrocube.core.internal.server` |
| Discovery, routing, initial server, kicks, ping | `proxy-plugin` | |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **A static server list in the proxy configuration** | Every new instance means a proxy restart (D1). |
| **Kubernetes service discovery** | Ties the network to one orchestrator; the `servers` collection works anywhere. |
| **Picking the instance on the game server** | The proxy has the freshest view and is the one that connects. Game servers only resolve what only they know (islands, friends). |
| **A dedicated job runner process** | One more thing to deploy; the leases let any server run jobs. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Which orchestrator runs the instances? | Docker Compose for the first deployments |
| Q2 | How many players per instance? | 150, adjusted after load tests |

## 8. Testing plan

* A starting instance is registered by the proxy once `ready`, and unregistered within 15 seconds of
  its last heartbeat.
* `Destination.game` never picks a draining, full or dead instance.
* Draining an instance moves its players and stops it once empty.
* A job runs on one server; killing it moves the job to another within the lease time.
