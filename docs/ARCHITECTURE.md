# Architecture of the code

How the repository is put together: the modules, what each one owns, the seams between them and the
paths a call takes through them. It stays above the level of files. For the build itself see
[BUILD.md](BUILD.md), and for the inside of the world format see [pump/ARCHITECTURE.md](pump/ARCHITECTURE.md).

## The network at runtime

```
                players
                   │
           ┌───────▼────────┐
           │ Velocity proxy │  + proxy-plugin (no code yet)
           └───┬───┬────┬───┘   modern forwarding (VELOCITY_SECRET)
       ┌───────┘   │    └────────┬────────────┐
 ┌─────▼────┐ ┌────▼─────┐ ┌─────▼────┐ ┌─────▼────┐
 │  lobby   │ │  alpha   │ │   beta   │ │ sandbox  │   one Minestom process each, one shadow jar each
 │  :25565  │ │  :25566  │ │  :25567  │ │  :25568  │
 └─────┬────┘ └────┬─────┘ └─────┬────┘ └─────┬────┘
       └───────────┼─────────────┴────────────┘
           world directories on disk (PUMP format), logs/
```

Each game server is a separate JVM. They share code (the `core` modules, bundled into every jar), not state:
nothing in the code talks between servers yet.

## Repository layout

```
pyrocube-network/
├── buildSrc/          convention plugins (network.java-common, .minestom-server, .velocity-plugin) and RunNetwork
├── core/
│   ├── api/           what servers compile against
│   └── internal/      what servers run with: implementations, the PUMP world format, logback.xml
├── lobby/             game servers: one PyroServer subclass each
├── alpha/
├── beta/
├── sandbox/         a server for trying things out by hand, not a game
├── proxy-plugin/      the Velocity plugin (empty)
├── gradle/            version catalog (libs.versions.toml), wrapper
├── docs/              this, BUILD.md, api/, pump/, designs/
├── scripts/           sync of docs/designs/ with the Obsidian vault
└── run/               (generated) working directories of development servers
```

## Modules and the dependency rule

```
 lobby / alpha / beta / sandbox ──compileOnly──▶ core:api ◀──api── core:internal
                               └──runtimeOnly──────────────────────▶ core:internal

 proxy-plugin ──compileOnly──▶ core:api, velocity-api   (nothing bundled yet)
```

| Module                              | Owns                                                                                                      | Depends on                                                    |
|-------------------------------------|-----------------------------------------------------------------------------------------------------------|---------------------------------------------------------------|
| `core:api`                          | the contracts and the thin code every server shares: `PyroServer`, the console, logging, the worlds api   | Minestom, slf4j                                               |
| `core:internal`                     | the implementations of the api's services, the PUMP world format and its tools, the logging configuration | `core:api`, zstd-jni, JLine                                   |
| `lobby`, `alpha`, `beta`, `sandbox` | what is specific to one game (or, for `sandbox`, to testing by hand)                                      | `core:api` to compile, `core:internal` and logback at runtime |
| `proxy-plugin`                      | the proxy side (nothing yet)                                                                              | Velocity api                                                  |

**The one rule: a server compiles against `core:api` only.** It cannot import a class of `core:internal`,
so the implementation (the world storage above all) can change without touching a server. The build
enforces it through the configurations above, set once by the `network.minestom-server` plugin.

A game server is meant to stay small: it says what is particular to it and gets everything else from
`PyroServer`. Systems shared by several games (see the [designs](designs/README.md)) belong in `core`, never in
a game module, and never name a game: the game configures them.

## `core:api`

Package root `net.pyrocube.core.api`.

| Package   | What it is                                                                                                                                                                                                                                                                                                                                                                 |
|-----------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `server`  | `PyroServer`, the base class of every Minestom server: environment, Minestom init, Velocity forwarding, lifecycle hooks, world bookkeeping, shutdown. `ServerCommands`, the built-in console commands (`help`, `stop`, `list`, `status`, `save-all`, `say`, `kick`) and their completion. `LogSender`, the console as a command sender whose replies go to the log         |
| `console` | the console contract: `ConsoleService` (the service an implementation provides), `Console`, `ConsoleHost` (what a console asks of its server: run a line, complete a line, stop), `ConsoleCommand` (a command only the console sees), `Consoles` (picks the implementation) and `PlainConsole` (the fallback that reads stdin lines)                                       |
| `world`   | the worlds api: `World` (a Minestom instance kept on disk, with its `players()` and `data()` `NbtStore`s, backup, stats), `WorldConfig` (how a world is opened), `EntityCodec`/`StoredEntity` (custom entities saved with their chunk), `Worlds` (entry point and maintenance tools: verify, compact, convert) and `WorldService` (the service an implementation provides) |
| `log`     | `Log`, the `pyrocube.<component>` slf4j logger hierarchy every module logs through                                                                                                                                                                                                                                                                                         |

Documented for users in [api/WORLDS.md](api/WORLDS.md) and [api/CONSOLE.md](api/CONSOLE.md).

## `core:internal`

Package root `net.pyrocube.core.internal`.

| Package   | What it is                                                                                                                                                                                                                                                                                                                                                                                                                 |
|-----------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `world`   | `PumpWorldService`, the `WorldService` over PUMP: turns a `WorldConfig` into PUMP options, a `PumpChunkLoader` and a Minestom instance, and wraps them as a `PumpWorld` (autosave, save, backup, close). The player and data stores are shared, reference counted, by every dimension of one world directory. `CodecAdapter` bridges an api `EntityCodec` to the loader's own                                              |
| `console` | `JLineConsoleService`/`JLineConsole`, the interactive console: line editing, history, Tab completion, log lines printed above the prompt. Returns no console when the process has no terminal                                                                                                                                                                                                                              |
| `pump`    | the PUMP world format, a library in its own right with no dependency on the rest of the network: `io` (bytes, XXH64, Zstandard, NBT), `chunk` (chunk model and codec), `region` (region files and storage), `level` (level data and named compounds), `entity`, `concurrent`, `minestom` (the chunk loader and mappers), `anvil` (conversion) and the command line tools. See [pump/ARCHITECTURE.md](pump/ARCHITECTURE.md) |
| resources | `logback.xml` (console and rolling `logs/latest.log`, `LOG_DIR` and `LOG_LEVEL`) and the two `META-INF/services` files                                                                                                                                                                                                                                                                                                     |

Inside `pump`, the chunk model is the seam: `minestom` and `anvil` know Minestom or Anvil, `chunk`,
`region` and `level` only know bytes and NBT, so the format runs in tools and tests without a server.

## The seams: `ServiceLoader`

`core:api` never names a class of `core:internal`. Each service is an interface in the api, looked up
with `java.util.ServiceLoader` and registered in `core:internal/src/main/resources/META-INF/services/`:

| Api interface            | Looked up by            | Implementation                         | Without it                                                            |
|--------------------------|-------------------------|----------------------------------------|-----------------------------------------------------------------------|
| `world.WorldService`     | `Worlds` (once, lazily) | `internal.world.PumpWorldService`      | `IllegalStateException`: add `core:internal` to the runtime classpath |
| `console.ConsoleService` | `Consoles.open`         | `internal.console.JLineConsoleService` | `PlainConsole`, which runs the lines of stdin without editing         |

The same seam is what tests use: `core:api`'s tests register a `FakeWorldService` in their own
`META-INF/services`, so `PyroServer` and `Worlds` are tested without PUMP. The shadow jars merge the
service files of every jar (`mergeServiceFiles`) and keep the classes found this way out of minimization.

A new shared system follows the same shape when its implementation is heavy or should be swappable: an
interface and an entry point in `core:api`, the implementation in `core:internal`, one line in a services
file. When it is small and has nothing to hide, it is just a class in `core:api`.

## Lifecycle of a server

```
main() ─▶ new XServer() ─▶ PyroServer.start()
            │
            ├─ read SERVER_HOST, SERVER_PORT, VELOCITY_SECRET (minestom.development turns forwarding off)
            ├─ MinecraftServer.init(...)            with Velocity auth when there is a secret
            ├─ shutdown hook ─▶ stop()              SIGTERM, Ctrl+C, System.exit
            ├─ ServerCommands.register              built-in commands
            ├─ onInitialize()                       the server's own setup: openWorld, events, commands
            ├─ server.start(host, port)             listening
            ├─ Consoles.open(name, host)            JLine or plain console
            └─ onPostInitialize()

stop()  (once; from the shutdown hook, which `stop` in the console triggers through System.exit)
            ├─ close the console
            ├─ onStop()
            ├─ close every World, last opened first  each one saves its chunks, level and stores
            └─ MinecraftServer.stopCleanly()
```

A server overrides `onInitialize` (required), `onPostInitialize` and `onStop`, and uses `openWorld`, `log()`
and `env`. Everything else in the list is the same for every server.

## Path of a world call

```
server            PyroServer.openWorld(DimensionType.OVERWORLD)   remembers the World to close it on stop
core:api          Worlds.open(WorldConfig) ─▶ ServiceLoader ─▶ WorldService
core:internal     PumpWorldService.open
                    ├─ PumpOptions / PumpLoaderOptions   from the WorldConfig (policies, codecs, migration)
                    ├─ PumpChunkLoader                   passed to createInstanceContainer, restores the level
                    ├─ shared stores                     players (per UUID) and data (per name)
                    └─ PumpWorld                         instance + loader + stores + autosave task
pump              PumpChunkLoader ─▶ MinestomChunkMapper ─▶ PumpStorage ─▶ PumpRegionFile ─▶ disk
```

The server only ever holds a `World` and its `InstanceContainer`; the types in the last two lines never
reach it.

## Tools outside a server

The maintenance tools are `main` classes in `core:internal` (`PumpVerifyTool`, `PumpConvertTool`,
`StateTable`), run through Gradle tasks of `:core:internal` (`verifyWorld`, `convertWorld`,
`dumpStateTable`) and reachable from code through `Worlds` (`verify`, `compact`, `anvilToPump`, ...). See
[pump/OPERATIONS.md](pump/OPERATIONS.md).

## Build

`buildSrc` holds three convention plugins, so a module's `build.gradle.kts` is a plugin id and little more:

| Plugin                    | Used by        | Adds                                                                                     |
|---------------------------|----------------|------------------------------------------------------------------------------------------|
| `network.java-common`     | every module   | JDK 25 toolchain, version from `gradle.properties`, Spotless, JUnit                      |
| `network.minestom-server` | game servers   | the dependency rule, the shadow jar in `build/network-jars/`, `runServer`, `writeLaunch` |
| `network.velocity-plugin` | `proxy-plugin` | Velocity api, the shadow jar                                                             |

The root project adds `buildNetwork`, `runNetworkDev` (`RunNetwork.kt`, every server in one task) and
`cleanNetworkRuntime`. Versions live only in `gradle/libs.versions.toml`. Details in [BUILD.md](BUILD.md).

## Tests

Tests sit next to the code they test, in the same package, under `src/test/java`:

* `core:api`: the console, the built-in commands, `PyroServer` and the worlds api against the fake service.
* `core:internal`: every layer of PUMP, crash recovery, conversion, the loader on a real Minestom, the JLine console,
  the logging configuration. `GoldenFormatTest` pins the bytes on disk.
* `examples` packages hold the code shown in the docs (`WorldApiExamples`, `pump/examples`), compiled and run by a
  test so the docs cannot drift from the api.
* `pump/perf` is tagged `perf`: excluded from `test`, run by `:core:internal:perfTest`.

The game servers have no tests yet.

## Documentation

| Where                  | What                                                                                                                                                                                                                                                                                                                                       |
|------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `README.md`            | quick start, configuration, writing a server                                                                                                                                                                                                                                                                                               |
| `docs/ARCHITECTURE.md` | this                                                                                                                                                                                                                                                                                                                                       |
| `docs/BUILD.md`        | the build                                                                                                                                                                                                                                                                                                                                  |
| `docs/api/`            | the api for servers: worlds, console                                                                                                                                                                                                                                                                                                       |
| `docs/pump/`           | the PUMP format: usage, on-disk format, operations, architecture, performance                                                                                                                                                                                                                                                              |
| `docs/designs/`        | designs of the systems to come, a copy of the Obsidian vault kept in sync by `../scripts/docs/obsidian_to_docs.py` and `../scripts/docs/docs_to_obsidian.py`. Every sync is numbered and recorded in `docs/designs/.sync.json`; `scripts/designs_status.py "<vault designs>"` says what changed on each side since and which script to run |
