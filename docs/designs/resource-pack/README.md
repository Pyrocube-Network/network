# Resource pack pipeline

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md) (models the content
needs), [Web API](../web-api/README.md) (hosting). **Used by:** [items](../items/README.md)
(models), [HUD](../hud/README.md) (icons), [mechanics](../mechanics/README.md) (sounds),
[blocks](../blocks/README.md). **Code:** a Gradle task in `buildSrc`, sources in a `resource-pack/`
folder, sending in `core:api` (not written yet).

## 1. Purpose

Custom items need models and textures, the HUD needs icons, abilities need sounds. All of it reaches
players in one resource pack. This design defines where the pack's sources live, how it is built
reproducibly, how it is checked against the content, where it is hosted, and how servers send it.

## 2. Requirements

| # | Requirement |
|---|---|
| K1 | One pack for the whole network, so moving between games does not reload it. |
| K2 | The same sources always build the same file (same hash), so clients do not download it again for nothing. |
| K3 | Every model the content refers to is in the pack, checked before players see a missing texture. |
| K4 | Simple items need only a texture: their model definition is generated. |
| K5 | Players get the pack before they enter the world, and a refusal is handled. |

## 3. Non-goals

* **Per-player packs.** One pack for everyone.
* **Shaders and core shader tricks.**

## 4. Design

### 4.1 Sources

```
resource-pack/
  pack.mcmeta
  assets/pyrocube/             shared: the systems' HUD, menus and sounds, shared content
    textures/item/…
    models/item/…              hand-made models, when a texture is not enough
    items/…                    hand-made item model definitions
    font/hud.json              icons (§4.4)
    textures/font/…
    sounds.json, sounds/…
  assets/alpha/                the content of one game, in the same layout
    textures/item/flame_sword.png
  assets/beta/
```

The folder is in the repository, next to the code, so content and its look change in the same
commit.

**One namespace per game.** Ids are unique only within a game
([registry §4.4](../registry/README.md#44-ids)), but the pack is one for the network (K1), so the look of a
game's content is in the game's namespace: alpha's item `pyrocube:token` draws `alpha:token`, beta's
draws `beta:token`, and they never collide. Shared content uses `pyrocube`, which every game may use.
Validation (§4.3) refuses content of a game that points into another game's namespace.

### 4.2 Building

`./gradlew buildResourcePack`:

1. copies `resource-pack/`;
2. **generates** item model definitions (`assets/<namespace>/items/<path>.json`) and simple models for every
   texture in `textures/item/` that has no hand-made definition (K4);
3. writes `pack-manifest.json`: every item model id, font and sound in the pack;
4. zips it **reproducibly**: entries sorted, fixed timestamps, fixed compression, so identical sources
   give an identical file (K2);
5. computes its SHA-1 (what the client checks).

### 4.3 Checking against the content

At server start, in the registry validation step ([registry §4.6](../registry/README.md#46-validation)),
every `item_model` used by an item and every sound used by a mechanic is looked up in the manifest of
the pack the server will send. A missing one is a problem: the start fails in production and is a
warning in development (K3).

### 4.4 Fonts for the HUD

* Icons are glyphs of the font `pyrocube:hud`, in the Unicode private use area (`U+E000` and up),
  defined by bitmap providers in `font/hud.json`.
* A `space` provider gives negative and positive spaces for small alignments.
* The HUD and lore use a generated Java class of constants (`HudGlyphs.HEART = "\uE001"`) built from
  the font file, so code never repeats code points.
* The build also writes the advance width of every glyph of the default font and of the pack's fonts
  to a table, which holograms use to size their click boxes
  ([holograms §4.7](../holograms/README.md#47-clicks)).

### 4.5 Hosting

* The deploy uploads the built pack to the `resource_packs` GridFS bucket, with a document
  `{ _id: <sha1>, size, built: ISODate, commit, active: true }`; the previous active pack stays
  available.
* The web API serves `GET /v1/pack/<sha1>.zip` from GridFS. The url contains the hash, so it never
  changes and the reverse proxy caches it forever.
* `RESOURCE_PACK_URL` and `RESOURCE_PACK_SHA1` can point servers to another host instead.

### 4.6 Sending

* Servers read the active pack at start (or the environment override).
* In the configuration phase (`AsyncPlayerConfigurationEvent`), the server sends the pack request
  (Adventure's `ResourcePackRequest`, with id, url, hash, a prompt, and `required`), so it is
  downloaded before the player enters the world (K5).
* The client keeps packs by hash: moving to another server or game sends the same pack, which is not
  downloaded again (K1).
* **Refused or failed** (`PlayerResourcePackStatusEvent`): the pack is required, so the player is
  disconnected with a message explaining why and how to enable server packs.
* A new pack reaches players at their next join or server change.

### 4.7 Custom armour

Worn armour can have its own textures, not only the item in hand:

* Armour items set the `equippable` component with an **asset id** (`pyrocube:ember`). The pack holds
  `assets/pyrocube/equipment/ember.json` and the layer textures
  (`textures/entity/equipment/humanoid/ember.png`, `.../humanoid_leggings/ember.png`).
* The build generates the equipment file for every texture pair under
  `resource-pack/assets/pyrocube/textures/entity/equipment/`, like item models (§4.2), and adds the
  asset ids to the manifest, so validation checks them (§4.3).
* Item skins can change the asset id too ([items §25](../items/README.md#25-skins)).

### 4.8 Custom block states

* The block allocator ([blocks §4.9](../blocks/README.md#49-custom-block-looks)) keeps
  `resource-pack/block_states.lock`: one line per custom block of each game (`alpha pyrocube:smelter`),
  with its note block or mushroom state. Every game draws from the same states, the pack being one.
  The lock is committed; new blocks get the next free state, existing ones never move.
* The build writes `assets/minecraft/blockstates/note_block.json` (and the mushroom ones) from the
  lock: every allocated state points to its custom model, every unallocated state to the vanilla
  note block.
* Running out of states is a build error, with the list of the largest users, long before it
  happens in production.

### 4.9 Menu textures

Menus with their own background ([menus §4.13](../menus/README.md#413-custom-backgrounds)) use font
glyphs:

* Each background is a PNG in `textures/font/menu/`, exactly the size of the chest texture it covers.
  The build adds a bitmap provider for it in the font `pyrocube:menu`, with the ascent that aligns it
  to the menu's top.
* A generated class `MenuGlyphs` gives each background with the negative space before it
  (`MenuGlyphs.AUCTION_HOUSE`), so code writes the title as `background + title text`.

### 4.10 Translations

* Every translation key of the content ([registry §4.13](../registry/README.md#413-translations)) is
  written to `assets/pyrocube/lang/en_us.json` with its English text.
* Other languages come from `content/lang/<locale>.json` files (`es_es.json`, `de_de.json`)
  maintained by translators; missing keys fall back to English on the client.
* Messages of the server (chat, menus) use translation keys too, in `assets/pyrocube/lang/` with the
  `pyrocube.` prefix, so menus show in the player's client language without the server knowing it.
* A key has one text: a key written with two different English texts (two games' content using one
  key) is a build error. Keys of a game's content include the game ([registry §4.13](../registry/README.md#413-translations)).
* A report lists, per language, the percentage of keys translated, as part of the build output.

### 4.11 Version overlays

Clients of several game versions can connect through the proxy (ViaVersion-style translation is not
assumed). The pack format changes between versions:

* `pack.mcmeta` declares the supported format range and **overlays**: folders applied only for some
  formats (`overlay_older/`), for files whose format changed (item model definitions).
* The supported range is a setting of the build; the pack is tested by loading it in each supported
  client version as part of release checks.

### 4.12 Size budget

A large pack slows every first join. The build enforces a budget:

* the zipped pack under 50 MB, with a warning at 40 MB;
* textures at most 256×256 (larger only on an allow-list for menu backgrounds);
* sounds in Ogg Vorbis, mono for positional sounds, with a maximum bitrate;
* no unused files: a texture that no model, font or equipment file refers to is a build warning.

The build output lists the 20 largest files, so the budget is easy to act on.

### 4.13 Development loop

* `./gradlew devPack` builds the pack, and the development server serves it itself on
  `http://localhost:<port>/pack.zip` instead of GridFS.
* `/pack reload` (development only) rebuilds and resends the pack to online players, so a texture
  change is visible in seconds without reconnecting.
* Missing models in development show a visible "missing" texture and a warning in chat to the
  developer, rather than failing the start (§4.3).

## 5. Where the code lives

| What | Where |
|---|---|
| Sources | `resource-pack/` |
| Build, generation, manifest | `buildSrc` (a task), run by `buildNetwork` |
| Validation and sending | `core:api`, package `net.pyrocube.core.api.pack` |
| Hosting | GridFS, served by `web-api` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **A pack per game** | Every move between games would reload the pack (K1). |
| **Optional pack** | Without it items are purple cubes and the HUD shows boxes; the game is unplayable. |
| **A third-party host** | One more account and service; GridFS and the web API serve it with caching. |
| **Hand-written model files for every item** | Thousands of identical files (K4). |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Required pack for the lobby too? | yes, one pack everywhere |
| Q2 | Translations (languages) in the pack? | English only at first |

## 8. Testing plan

* Building twice from the same sources gives the same SHA-1.
* An item referring to a missing model fails validation; a texture without a definition gets a
  generated one.
* A refused pack disconnects with the message; an accepted one lets the player in.
* The pack url serves the exact bytes of the hash.
