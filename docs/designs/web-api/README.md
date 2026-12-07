# Web API

**Status:** Draft, 2026-12-07. **Depends on:** [Storage](../storage/README.md) (the documents it
reads), [Registry](../registry/README.md) (the published resources).
[Permissions](../permissions/README.md) (ranks, key limits), [Messaging](../messaging/README.md)
(online status, later). **Code:** a new module, `web-api`, its own process (not written yet).

## 1. Purpose

Players build tools around their game data: profile viewers, item value calculators, progress
trackers, leaderboards, Discord bots. A public, read-only HTTP API with player, profile and resource
endpoints lets them, for every game of the network at once: the endpoints take a game id and serve
whatever sections, currencies and markets that game has, with no endpoint written for one game.

This design defines the network's web API: what it serves, its JSON contract, how it respects what
each player chooses to make public, how keys and rate limits work, and how it runs without ever
slowing down a game server.

## 2. Requirements

| # | Requirement |
|---|---|
| W1 | **Read-only.** The API never changes game data. |
| W2 | **Never slows the game.** It runs in its own process, never calls a game server, and reads from MongoDB secondaries. |
| W3 | **Respects privacy.** A player chooses which categories of their data are public; what they hide is never served. |
| W4 | **A stable contract.** The JSON shape is versioned and built from allow-lists, independent of how storage lays out documents. |
| W5 | **Familiar formats.** Inventories in the format community tools for Minecraft servers already read (base64 of gzipped NBT). |
| W6 | **No game code.** Content definitions come from the published resources; player data from the documents. The API does not depend on `core:api` or Minestom. |
| W7 | **Accountable use.** Player data needs a key tied to a player, with a rate limit. Content definitions are open. |
| W8 | **Safe input.** Nothing a request contains reaches a database query without being parsed and checked. |
| W9 | **Any game.** No endpoint, field or rule names a game. A game with profiles, currencies or markets appears in the API by having them. |

## 3. Non-goals

| Not in this design | Who does it |
|---|---|
| Writing anything to the game (buying, trading, changing settings) | nobody: the API is read-only |
| Online status ("on alpha-2 now") | needs presence ([messaging §4.5](../messaging/README.md#45-presence)); a later endpoint |
| Auctions, bazaar, leaderboards | [economy §4.9](../economy/README.md#49-auction-house), [skills §4.7](../skills/README.md#47-leaderboards); later endpoints in this API |
| A website, developer portal or OAuth login | later, if keys issued in game are not enough (§14) |
| Real-time data | data is as of the last save (§9) |

## 4. Architecture

```
 tools, websites, bots
        │ HTTPS
        ▼
 reverse proxy           TLS, gzip, per-IP limits for keyless endpoints, access logs
        │ HTTP
        ▼
 web-api × N             stateless; JDK HttpServer on virtual threads
        │ reads (secondaryPreferred), and the api_keys / api_usage collections
        ▼
 MongoDB replica set ◄── game servers write players, profiles, members (primary)
                     ◄── game servers publish resources at start
```

* **Its own process and module** (W2, W6). It reads what game servers saved and published; it never
  calls them, so a game server under load, restarting or down does not affect the API, and API
  traffic does not affect players.
* **Reads go to secondaries** (`readPreference=secondaryPreferred`), so API reads do not compete with
  game saves on the primary. The only writes are the rate-limit counters (§8), on the primary.
* **Stateless**: any instance answers any request. Several instances run behind the reverse proxy.
* **Built with the JDK's own HTTP server** (`com.sun.net.httpserver.HttpServer`) with a
  virtual-thread executor, and the MongoDB sync driver, which also writes JSON (`JsonWriter` with
  converters). No web framework and no JSON library for a handful of read-only endpoints (§13).

## 5. Conventions

| | |
|---|---|
| **Base url** | `https://api.<network domain>/v1/` |
| **Methods** | `GET` (and `HEAD`). Anything else is `405`. |
| **Format** | JSON, UTF-8, field names in `snake_case`. |
| **Envelope** | Every response has `success`. A success adds its data (`"profile": {...}`); a failure adds `cause`. |
| **Ids** | UUIDs as strings with dashes (`"069a79f4-44e9-4726-a5be-fca90e38aaf5"`); content ids as keys (`"pyrocube:flame_sword"`). |
| **Times** | Epoch milliseconds (numbers), as most game APIs and their tools use. |
| **Text** | Plain text in `name` and `description`; the full text component in `name_component` where colours matter. |
| **Versioning** | `/v1/` changes only by adding fields. A change that removes or changes a field is `/v2/`, and `/v1/` keeps working for at least six months after `/v2/` exists. Tools must ignore fields they do not know. |

Errors:

| Status | `cause` | When |
|---|---|---|
| 400 | `Malformed UUID`, `Missing parameter: uuid`, ... | the request is wrong |
| 403 | `Invalid API key` | missing, unknown or revoked key on an endpoint that needs one |
| 404 | `No such player`, `No such profile`, `No such resource` | |
| 429 | `Rate limit reached` | with the rate-limit headers (§8) |
| 503 | `Data unavailable, try again` | MongoDB did not answer in time |

## 6. Endpoints

| Endpoint | Key | Returns |
|---|---|---|
| `GET /v1/player?uuid=` or `?name=` | yes | the account: name, first and last join, rank, account sections the player allows (network-wide achievements), and the list of their profiles per game |
| `GET /v1/profiles?uuid=&game=` | yes | every profile of the player in the game, with their members |
| `GET /v1/profile?id=` | yes | one profile, with its members |
| `GET /v1/resources` | no | the published registries of each game and of `network`, with their number of entries and when they were last published |
| `GET /v1/resources/{game}/{registry}` | no | the public form of every entry of a registry of one game: `items`, `modifiers`, `mechanics`, `quests`, `stats`, `blocks`, `entities`, `sections`. Ids are unique only within a game ([registry §4.4](../registry/README.md#44-ids)): `{game}` is a game id, or `network` for the network-wide entries (account sections, account quests and currencies). Retired entries only with `?retired=true`. |
| `GET /v1/pack/{sha1}.zip` | no | the network's resource pack with that hash, from GridFS; cached forever ([resource pack §4.5](../resource-pack/README.md#45-hosting)) |
| `GET /v1/status`, `GET /v1/status/player?uuid=` | no, yes | [network status](#network-status), [online status](#online-status) |
| `GET /v1/auctions…`, `GET /v1/bazaar` | no (player auctions: yes) | [auctions](#auctions), [bazaar](#bazaar), for games that open them ([economy §4.19](../economy/README.md#419-games-and-the-economy)); `404` for the others |
| `GET /v1/leaderboards`, `GET /v1/guild` | no, yes | [leaderboards](#leaderboards), [guilds](#guilds) |
| `GET /v1/resources/changes`, `GET /v1/openapi.json` | no | [resource changes](#resource-changes), [OpenAPI description](#openapi-description) |
| `GET /v1/key` | yes | the key's owner, its limit and what is left in the current minute |

### A profile

```json
{
  "success": true,
  "profile": {
    "id": "e6c1d1f0-7a2b-4c1e-9d3f-2b8e5a4c6d10",
    "game": "alpha",
    "name": "Mango",
    "created": 1764612005000,
    "members": {
      "069a79f4-44e9-4726-a5be-fca90e38aaf5": {
        "joined": 1764612005000,
        "last_save": 1765101600000,
        "hidden": [],
        "inventory": {
          "main":  { "type": 0, "data": "H4sIAAAAAAAA/+3..." },
          "ender": { "type": 0, "data": "H4sIAAAAAAAA/+3..." }
        },
        "quests": {
          "active": { "pyrocube:spider_trouble": { "stage": 0, "progress": [7], "started": 1765101600000 } },
          "done":   { "pyrocube:welcome": { "times": 1, "last": 1765015200000 } }
        },
        "skills": { "pyrocube:mining": { "xp": 125000 } }
      },
      "853c80ef-3c37-49fd-aa49-938b674adae6": {
        "joined": 1764700000000,
        "last_save": 1765090000000,
        "hidden": ["inventory", "quests"],
        "skills": { "pyrocube:combat": { "xp": 40200 } }
      }
    },
    "shared": {
      "bank": { "balances": { "pyrocube:coins": 1250000 } }
    }
  }
}
```

* **Sections** appear under the path of their id (`pyrocube:quests` → `quests`). Which sections exist,
  and the category of each, comes from the published `sections` registry
  ([storage §4.4](../storage/README.md#44-sections)), so a new section of a new system appears in the
  API without changing the API, if it has a category.
* **`hidden`** lists the categories the member made private, so tools can say "API disabled" instead
  of showing empty data.
* **Inventories** are `{ "type": 0, "data": <base64 of the gzipped NBT> }`. The NBT is the container
  as storage keeps it ([storage §4.5](../storage/README.md#45-encoding)): `{i: [{Slot, id, count,
  components}, ...]}`, items in Minecraft's current item format (data components, with `custom_data`
  holding `pyrocube:id` and the copy's state, [items §5](../items/README.md#5-anatomy-of-a-stack)).
  Storage keeps it uncompressed; the API gzips it when it serves it.
* **The section data is converted generically** from the stored documents: strings, numbers,
  booleans, documents and arrays as they are; dates as epoch milliseconds; item containers as above.
  Storage only stores these types in sections, by rule, so the API needs no code per section.
* **Never served** (W4): `lease`, `version`, `index`, `schema`, the API settings themselves (only
  `hidden`), deleted profiles, and anything a later system marks as internal. The response is built
  field by field from an allow-list; a document is never sent as it is.

### A resource

```json
{
  "success": true,
  "last_updated": 1765101600000,
  "items": [
    {
      "id": "pyrocube:flame_sword",
      "name": "Flame Sword",
      "material": "minecraft:iron_sword",
      "rarity": "legendary",
      "category": "sword",
      "stats": { "pyrocube:damage": 120, "pyrocube:strength": 40, "pyrocube:crit_chance": 10 },
      "abilities": [
        { "name": "Blink", "trigger": "right_click", "mechanic": "pyrocube:teleport_forward",
          "params": { "distance": 8 }, "mana": 50, "cooldown": 2000,
          "description": ["Teleports you 8 blocks ahead."] }
      ]
    }
  ]
}
```

The `data` of each published entry ([registry §4.7](../registry/README.md#47-publishing-for-the-web-api))
is served as it was published, with its id. Publishing already decided what is public.

### Network status

`GET /v1/status` (no key) returns the players online per game and in total, the games in maintenance
([servers §4.7](../servers/README.md#47-maintenance-mode)) and the active feature flags with their end
([registry §4.12](../registry/README.md#412-feature-flags)). It is built from the `servers` collection
every 10 seconds by each API instance and served from memory, so status pages can poll it freely.

### Online status

`GET /v1/status/player?uuid=` (key) returns `{ online: true, game: "alpha", since }` from presence
([messaging §4.5](../messaging/README.md#45-presence)). It is governed by a new privacy category,
`online`, **off by default**: where someone plays right now is more sensitive than their inventory.
The instance id is never shown, only the game.

### Auctions

| Endpoint | Key | Returns |
|---|---|---|
| `GET /v1/auctions?game=&page=` | no | active auctions, 1000 per page, sorted by end time, with the item decoded like inventories |
| `GET /v1/auctions/player?uuid=` | yes | active and recently ended auctions of a player (respects the `auctions` category) |
| `GET /v1/auctions/ended?game=` | no | auctions sold in the last 60 seconds, with their price: what price trackers need |

* The active list is built by a job every 60 seconds into pre-encoded pages in memory, not queried
  per request; the response says when it was built. Scraping every page every minute is the expected
  use, so it must be cheap.
* Sellers and bidders are shown by uuid; `auctions` hides a player's own listing
  page, not the public market.

### Bazaar

`GET /v1/bazaar?game=` (no key) returns every product with its top 30 buy and sell orders aggregated
by price, the instant prices and the volume of the last 7 days
([economy §4.10](../economy/README.md#410-bazaar)). Rebuilt every 20 seconds.

### Leaderboards

`GET /v1/leaderboards?game=&board=` (no key) returns a leaderboard as computed by its job
([skills §4.7](../skills/README.md#47-leaderboards)): its entries, their values and when it was
computed. `GET /v1/leaderboards?game=` lists the boards.

### Guilds

`GET /v1/guild?id=|name=|player=` (key) returns a guild: name, tag, level, members with their role and
join date, and its public description ([social §4.6](../social/README.md#46-guilds)).

### Resource changes

`GET /v1/resources/changes?since=<ISO date>&game=&registry=` (no key) returns the content changelog
([registry §4.14](../registry/README.md#414-content-changelog)): what was added, changed or retired,
by build. Tools refresh their copy of the resources only when something changed.

## 7. Privacy

Each player decides which **categories** of their data the API shows (W3).

* The settings are in `players.api` ([storage §4.2](../storage/README.md#42-collections)):
  `{ inventory: true, quests: true, skills: true, bank: false, ... }`, one entry per category. A
  category missing from the settings uses its default.
* Each section has a category ([storage §4.4](../storage/README.md#44-sections)); a section without
  one is never served. Several sections can share a category (the inventory and the ender chest are
  both `inventory`).
* **Shared profile data** (a shared bank) is shown only if every member allows its category, because
  it belongs to all of them.
* Players change their settings in a menu (`/api settings`), on any server. A change applies to the
  API at the player's next save.
* The account itself (name, first and last join, rank, list of profiles) is always public, as it is
  in-game.

## 8. Keys and rate limits

**Keys** (W7):

* A player gets a key in game with `/api new`. It is shown once, in a chat message the player can
  click to copy, and replaces their previous key. `/api revoke` removes it.
* A key is a random UUID (version 4), sent in the `API-Key` header.
* Keys are stored hashed: `api_keys` documents are `{ _id: <SHA-256 of the key>, owner: <uuid>,
  created, revoked, limit }`. A copy of the database does not reveal any key.
* A key of a banned player stops working ([moderation](../moderation/README.md)).
* Logs show the first characters of the key's hash, never the key.

**Rate limits:**

* Per key: **120 requests per minute** by default, raised per key (`limit`) for trusted tools.
* Counted in MongoDB, so every instance of the API shares the same count: one atomic upsert per
  request into `api_usage`, `{ _id: "<key hash>:<minute>", count, expires }`, with a TTL index that
  removes old windows.
* Every response to a keyed request has `RateLimit-Limit`, `RateLimit-Remaining` and
  `RateLimit-Reset` (seconds until the next window). Over the limit: `429`.
* Keyless endpoints (resources) are limited per IP by the reverse proxy, and are cached (§9).
* One write per request is fine at the network's scale. If it is not, counters move into each
  instance's memory, with the limit divided by the number of instances.

### Application keys

Personal keys suit scripts. Websites and bots that serve many people get an **application key**:

* Requested with `/api app create <name> <url>`; staff approve it in a menu, choosing its limit
  (600 to 6000 requests per minute).
* An application key is stored like a personal key, with `kind: "app"`, its name, url and approver.
  It belongs to the player who requested it, and stops working if they are banned.
* Application owners see their usage of the last 7 days with `/api app usage`, from `api_usage`
  aggregates.
* Abuse (scraping private data through many personal keys, reselling access) gets keys revoked and
  is recorded in `staff_actions`.

## 9. Freshness and caching

* **Data is as of the last save:** at most 5 minutes old while the player is online
  ([storage §5.4](../storage/README.md#54-saving)), and exact once they have left. Each member has
  `last_save`, so tools can tell.
* **Player and profile responses** are cached for 60 seconds per url in Valkey, shared by every
  instance ([storage §5.12](../storage/README.md#512-cache-in-valkey)), or in each instance's memory (a map with a
  size limit) when there is no Valkey. They are sent with `Cache-Control: private, max-age=60`. Cached
  responses still count against the rate limit.
* **Resources** change only when a server starts with new content. They are cached for 5 minutes,
  sent with `Cache-Control: public, max-age=300` and an `ETag` (from the registry's last publish), so
  tools can ask "has it changed?" and get `304`.

### Conditional requests

* Every response has an `ETag`: a hash of the encoded body (for documents, of their `version` and the
  owner's privacy settings, so it is computed without encoding).
* A request with `If-None-Match` and an unchanged ETag gets `304 Not Modified` with no body, and
  **does not count** toward the rate limit. Tools that poll a player every minute pay only when
  something changed.

### OpenAPI description

* `GET /v1/openapi.json` describes every endpoint, parameter and response shape, generated at build
  time from the response codecs, so the description cannot drift from what the API returns.
* The same description generates the reference page of the API documentation and the contract tests
  (§15).

## 10. Security

* **Input is parsed before use** (W8): UUIDs must match the UUID format (with or without dashes),
  names the Minecraft name rules (1–16 letters, digits, `_`), registry names one of the published
  registries. Only parsed values reach a query; no request text is ever put into a query as such.
* **Least privilege:** the API's MongoDB user can only read `players`, `profiles`, `members`,
  `resources`, `leaderboards`, the `resource_packs` bucket and `api_keys`, and write `api_usage`. It has no
  access to moderation, economy or social collections. A bug in the API cannot change game data.
* **Bounded queries:** every query has a time limit (`maxTimeMS`, 2 seconds); a timeout is `503`.
* **CORS** allows `GET` from any origin without credentials, so browser tools work. Putting a key in a
  public web page is the tool author's mistake, as with any API.
* **TLS** ends at the reverse proxy; the API listens on the private network only.
* **No secrets in game data** that the API could reveal: items keep none in `custom_data`
  ([items §19](../items/README.md#19-security)), sections expose only what their category allows.

## 11. Configuration

| Variable | Default | |
|---|---|---|
| `MONGO_URI` | required | The connection string of the read-mostly user, with `readPreference=secondaryPreferred`. |
| `MONGO_DATABASE` | `pyrocube` | |
| `VALKEY_URI` | none | The shared response cache ([storage §5.12](../storage/README.md#512-cache-in-valkey)). Unset: each instance caches in its memory. |
| `HTTP_HOST` | `0.0.0.0` | |
| `HTTP_PORT` | `8080` | |
| `RATE_LIMIT` | `120` | Requests per minute for a key without its own limit. |
| `LOG_DIR`, `LOG_LEVEL` | as the game servers | Same logging configuration. |

## 12. Where the code lives

| What | Where |
|---|---|
| The API | a new module `web-api`, `net.pyrocube.webapi`, a runnable jar like the servers' |
| Dependencies | `org.mongodb:mongodb-driver-sync`, logging. Not `core:api`, not Minestom (W6). |
| The contract with the game | the document layout of [storage §4](../storage/README.md#4-data-model) and the resources of [registry §4.7](../registry/README.md#47-publishing-for-the-web-api). Contract tests use the same example documents on both sides. |

## 13. Alternatives considered

| Alternative | Why not |
|---|---|
| **Game servers answering HTTP themselves** | Load on the game, a public port on game servers, and the API is down when a server is. |
| **A web framework (Spring Boot, Javalin)** | Dependencies and startup cost for a handful of read-only `GET` endpoints that the JDK's server handles. Reconsider if the API gains writes, logins or many endpoints. |
| **GraphQL** | Flexible queries are harder to rate limit and cache, and players know REST APIs of this kind. |
| **Serving the stored documents as they are** | It ties every tool to storage's layout, and one forgotten field leaks internal data (W4). |
| **OAuth and a developer portal** | Needs a website and accounts. Keys from an in-game command are tied to a player with no extra system. |
| **Rate limits in each instance's memory** | With several instances, a key gets the limit once per instance. MongoDB counters are exact. |
| **Decoding inventories to JSON** | Tools for Minecraft data already read NBT, the JSON form would be large, and an NBT-to-JSON conversion loses types (byte, short, arrays). |
| **Endpoints per game** (`/v1/alpha/islands`) | Every new game would need API code, and tools would be written for one game. Games differ by the sections, currencies and markets they have, which the generic endpoints already serve (W9). |

## 14. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Which categories are public by default? | all, with the settings menu to hide them |
| Q2 | Keys in game only, or also a developer portal later? | in game only |
| Q3 | What limit per key, and do ranks raise it? | 120 per minute, the same for everyone |
| Q4 | Which later endpoints matter first: auctions, leaderboards, online status? | after economy and messaging exist |
| Q5 | Is the name history of a player public? | no history kept, only the current name |

## 15. Testing plan

* **Contract:** example `players`, `profiles` and `members` documents give exactly the expected JSON
  (golden files); a new section with a category appears without code changes.
* **Privacy:** a member who hides `inventory` has no inventory in the response and `inventory` in
  `hidden`; the bank is hidden if any member hides `bank`; internal fields never appear.
* **Inventories:** the served data decodes (base64, gunzip, NBT) to the stored container byte for
  byte.
* **Keys:** missing, unknown and revoked keys get `403`; `/api new` replaces the old key; the stored
  document holds only the hash.
* **Rate limits:** the 121st request in a minute gets `429` with correct headers, across two API
  instances.
* **Input:** malformed UUIDs and names get `400`; an unknown registry gets `404`; nothing malformed
  reaches MongoDB.
* **Caching:** a second request within 60 seconds does not query MongoDB; resources answer `304` to a
  matching `If-None-Match`.
* **Least privilege:** with the API's database user, any write to `players` fails.
