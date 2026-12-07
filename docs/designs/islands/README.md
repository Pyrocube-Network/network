# Islands

**Status:** Draft, 2026-12-07. **Depends on:** the worlds api and PUMP,
[Storage](../storage/README.md) (MongoDB, GridFS, leases), [Servers](../servers/README.md)
(routing), [Regions](../regions/README.md) (building rules), [Messaging](../messaging/README.md),
[Blocks](../blocks/README.md) (machines and generators on islands). **Code:** api in `core:api`,
package `net.pyrocube.core.api.island`; hosting and the archives in GridFS in `core:internal`;
templates and upgrades in each game's content (not written yet).

## 1. Purpose

A game can give each profile a world of its own, an **island**: a private world created from a
template, built by the profile's members, visited by friends. The name comes from Project Alpha,
the first game that uses them, but nothing in the system is a skyblock: the template decides what the
world is (an island in the void, a house, a plot, a ship), and the game decides its size, upgrades
and rules. Islands must work with several instances of the game: a player can land on any of them,
and their island must load there, with exactly one instance hosting it at a time. This design defines how islands are created, stored, loaded, saved, routed to, unloaded
and protected.

## 2. Requirements

| # | Requirement |
|---|---|
| L1 | One island per profile, created from a template on the profile's first visit. |
| L2 | An island is hosted by at most one instance at a time; everyone on it is on that instance. |
| L3 | Any instance can host any island: island files are not tied to a server's disk. |
| L4 | Islands nobody is on are unloaded, so an instance can serve many profiles. |
| L5 | A crash loses at most a few minutes of an island, and never leaves it half saved. |
| L6 | Members build; visitors follow the island's settings. |
| L7 | Islands have a size limit, raised by upgrades the game defines. |
| L8 | Any game with profiles can use islands; no part of this system names a game. |

## 3. Non-goals

* **A game's shared worlds** (a hub): normal worlds, read-only content, opened by every instance.
* **Island levels and rankings**: later, as a job over island statistics.
* **Vanilla physics** (fluids, redstone): what islands need is in [blocks §4.5](../blocks/README.md#45-vanilla-behaviours-the-games-need).

## 4. Design

### 4.1 An island is a PUMP world

Each island is a small PUMP world directory, opened with the worlds api like any world
([WORLDS.md](../../api/WORLDS.md)): its own Minestom instance, its own regions, level data, custom
blocks and entities, autosave. Nothing about the format changes; only where the files come from and
go to.

The `islands` collection holds the rest:

```
{
  _id: "e6c1…",                              // the profile id
  template: "pyrocube:default",
  created: ISODate(…),
  border: 80,                                // radius in blocks, raised by upgrades (L7)
  lease: { server: "alpha-2", until: ISODate(…) } | null,
  version: 312,
  files: { "level.pdat": ObjectId("…"), "region/r.0.0.pump": ObjectId("…"), … },   // GridFS ids
  savedAt: ISODate(…),
  settings: { visitors: "friends", trusted: ["853c…"], banned: [] }
}
```

### 4.2 Files in GridFS

* Every file of the island's directory is stored in MongoDB **GridFS** (bucket `island_files`), and
  the island document lists the current id of each file (L3). MongoDB is already run and backed up, so
  islands need no new storage service.
* **Saving** (every 10 minutes while hosted, and when unloading): PUMP saves the world to the local
  directory as usual; then each file **changed since the last upload** is uploaded as a new GridFS
  file; then **one update** of the island document, filtered on the lease, replaces the `files` map
  and increases `version`. The switch is atomic: a crash during uploads leaves the previous map, and
  therefore the previous complete island (L5).
* Files no longer referenced are deleted by a job after a day, so the last versions stay available for
  support. The last three maps are kept in `islands_history` for restores.
* An island is small (an 80-block radius is a few regions), and only changed regions are uploaded.

### 4.3 Hosting

**Which instance hosts an island** is decided by a lease on the island document, exactly like a
player's ([storage §5.1](../storage/README.md#51-the-lease)) (L2):

```
a player goes to their island (or visits one)
  └─ islands document: lease held by a live instance?
       ├─ yes ──► send the player there (servers: Destination.island)
       └─ no  ──► pick the ready instance with the most room for islands,
                  that instance acquires the lease, downloads the files to a local directory,
                  opens the world, and the player is sent there
```

* An instance hosts at most `MAX_ISLANDS` islands (300 by default) and reports its count in the
  server list ([servers §4.1](../servers/README.md#41-the-server-list)).
* Members of a co-op who go to their island all end up on the instance that hosts it. Elsewhere (the
  hub, other islands) they can be on any instance.
* The lease is renewed with the instance's other leases; an instance that dies loses its islands'
  leases after 2 minutes, and the next visit loads the island from its last saved files.

### 4.4 Creating

On the first visit of a profile, the island is created from its template: a PUMP world stored in the
game's resources (`content/islands/<template>/`), copied, then saved and uploaded like any island. The
template also gives the spawn point. A game with several templates lets the player choose one when the
profile is created.

### 4.5 Unloading

An island with no players for 5 minutes is saved, uploaded, closed, its local directory deleted and
its lease released (L4). Machines on it catch up when it loads again
([blocks §4.6](../blocks/README.md#46-machines)).

### 4.6 Building and visitors

* Islands get the regions of the world name `island` ([regions §4.1](../regions/README.md#41-a-region))
  and a world region whose `build`, `break` and `interact` flags are `members`. The island is the
  region owner: members and trusted players may build; visitors may not (L6).
* **Visitors:** `settings.visitors` is `nobody`, `friends`, `coop` or `everyone`. `/visit <player>`
  checks it, then routes the visitor to the hosting instance (loading the island if needed).
* Members can **kick** and **ban** visitors; banned players cannot visit.
* **Border:** the instance's world border is the island's `border`, centred on the island (L7).
  Island upgrades raise it.

### 4.7 Deleting and restoring

* Deleting a profile marks its island deleted with the profile; files are kept for the profile's
  retention period, then removed by a job.
* Support can restore an island to one of its last three saved maps (`islands_history`), while it is
  not hosted.

### 4.8 Roles and permissions

Not every co-op member or trusted friend should be able to do everything on an island:

| Role | Who | Default permissions |
|---|---|---|
| owner | the profile's creator | everything, including deleting the profile |
| member | the profile's members | build, break, machines, workers, chests, kick visitors |
| trusted | players added by name (`settings.trusted`) | build and break; no machines, workers or chests |
| visitor | everyone else allowed in | look around, use public blocks (doors, warps) |

* The owner can change each permission per role and per player in an island settings menu; stored in
  `settings.permissions` of the island document.
* The region owner of the island answers flags from these permissions
  ([regions §4.2](../regions/README.md#42-flags)): `interact` on a chest asks "can this player open
  chests here?".

### 4.9 Upgrades

Islands grow through **upgrades**, bought in an upgrades menu. Upgrades are content of each game: a
key, its steps, and the cost of each step (a bundle of money and items,
[economy §4.21](../economy/README.md#421-costs-and-payments)). An example set:

| Upgrade | Read by | Steps |
|---|---|---|
| `size` (border) | this system | 80 → 240 blocks of radius, by 20 |
| `members` | this system (members of the profile) | 2 → 5 |
| `visitors` | this system (at once) | 5 → 25 |
| `warps` | this system (§4.14) | 1 → 5 |
| `workers` | [blocks §4.11](../blocks/README.md#411-worker-machines) | 5 → 25 |

* This system reads `size`, `members`, `visitors` and `warps`; any other upgrade is a limit that the
  system it belongs to reads by its key. A game without upgrades has fixed values.
* Upgrades are in the island document (`upgrades: { size: 3, workers: 2 }`), changed with atomic
  updates by the hosting instance, which applies them at once (the world border grows while players
  watch).

### 4.10 Island value

* Each placed custom block (machines and workers included) has a **value** in content. The island keeps a running total
  and counts per block id (`value: { total, blocks: { id: count } }`), updated on every place and
  break by the hosting instance, and saved with the island document.
* A full recount runs when the island loads if the stored counts are older than the region files
  (after a restore), so the total never drifts.
* The **island level** is computed from the value; it is shown on the island's sign, counts for profile
  XP ([skills §4.11](../skills/README.md#411-profile-level)) and has a leaderboard.

### 4.11 Island settings

From the settings menu, members with the permission choose:

* **Time and weather:** fixed time, real time, or cycling; clear or rainy, for everyone on the island.
* **Visitor spawn:** where visitors arrive (members arrive at their last position on the island).
* **PvP:** always off on islands, not a setting.
* **Music:** a track from unlocked ones, for everyone on the island.
* **Public listing** (§4.12).

### 4.12 Public islands

Islands can be **public**, with a title and description (filtered like chat):

* `/islands` opens a browser of public islands, sorted by **recent visits** (unique visitors in the
  last 24 hours), or by island level, with search.
* Each visit by a player to a public island adds the visitor to `island_visits { island, visitor,
  day }` (unique per day, TTL 7 days); a job aggregates the counts every 10 minutes into the island
  document.
* Visitors can **like** an island once a week; likes are a simple counter, used for a "featured"
  row.

### 4.13 Visitor limits and log

* At most `visitor limit` visitors at once (§4.9); others are told the island is full. Members and
  trusted players do not count.
* The last 50 visits (who, when, how long) are kept in the island document as a capped array, shown in
  a menu to members.
* Members can **kick** a visitor (sent to the hub) or **ban** them from the island
  (`settings.banned`). Staff in staff mode are never counted or listed.

### 4.14 Island warps

* Members place **warp points** (from a menu, at their position) with a name and an icon, up to the
  warps upgrade (§4.9).
* `/island warp <name>` teleports members; warps marked public are shown to visitors as destinations
  of the visit menu ("Visit Notch's island → Farm, Shop, Arena").
* Warps whose position becomes unsafe (blocks placed on them) are reported to the member and skipped.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| Islands api: `Islands`, `Island`, roles, settings | `core:api` | `net.pyrocube.core.api.island` |
| Hosting, creating, unloading, visitors, commands | `core:internal` | `net.pyrocube.core.internal.island` |
| GridFS upload and download of a world directory | `core:internal` | `net.pyrocube.core.internal.world` |
| Templates and upgrades of a game | the game's resources | `content/islands/`, `content/island_upgrades.json` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Islands on each instance's local disk** | A player would have to always land on the same instance, which breaks with deploys and crashes (L3). |
| **A shared network filesystem for PUMP files** | File locking and partial writes across machines are risky, and it is more infrastructure. |
| **Object storage (S3, MinIO)** | A good fit at large scale; GridFS needs nothing new for now. The upload and download code is the only part to change. |
| **One big world with all islands far apart** | One instance would host everyone's island; no horizontal scaling. |
| **Islands in the module of the first game that uses them** | Every other game that wants owned worlds (houses, plots) would copy the hardest code of the network: leases, uploads, routing. |
| **Uploading the whole island as one archive** | Simpler, but uploads everything each time; per-file uploads send only what changed. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Island size and upgrade steps, per game | 80 blocks of radius, upgrades by 20 up to 240 |
| Q2 | Can several islands per profile exist (other dimensions)? | no |

## 8. Testing plan

* Two instances trying to host the same island at once: one wins, the other routes to it.
* A crash in the middle of uploads leaves the island loadable at its previous version.
* An island saved on one instance and loaded on another is identical (blocks, machines, entities).
* An empty island unloads after the delay, and machines catch up when it loads again.
* Visitors cannot build; trusted players can; banned players cannot visit.
