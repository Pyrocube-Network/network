# Pyrocube network

The Minecraft network of Pyrocube: a [Velocity](https://papermc.io/software/velocity) proxy in front of
[Minestom](https://minestom.net) game servers, built with Gradle (JDK 25).

| Module | What it is |
|---|---|
| `lobby`, `alpha`, `beta` | The game servers: the lobby, Project Alpha (skyblock) and Project Beta (MMORPG). A new game gets the next Greek letter (`gamma`, ...). Each is a small class extending `PyroServer` that says what is specific to it. |
| `sandbox` | A server for trying out systems and content by hand: not a game, players spawn in creative. |
| `proxy-plugin` | The Velocity plugin (no code yet). |
| `core:api` | What servers compile against, **the only dependency a server imports**: `PyroServer`, `Log` and the [worlds api](docs/api/WORLDS.md). |
| `core:internal` | What servers get at runtime: the implementation of the api, including the [PUMP world format](docs/pump/README.md) (region storage, the Minestom chunk loader, Anvil conversion, tools, in `net.pyrocube.core.internal.pump`), and the logging configuration. Never imported. |

```
lobby / alpha / beta / sandbox ──compile──▶ core:api ◀──implements── core:internal
                               └──runtime──▶ core:internal
```

## Repository Structure & Git Workflow

This repository orchestrates the entire Pyrocube network using **Git Submodules**. Each module lives in its own repository under `Pyrocube-Network`:

- `core` (`core:api` & `core:internal`)
- `lobby`, `alpha`, `beta`, `sandbox`
- `proxy-plugin`
- `docs`

### Cloning the Project

Always clone with `--recurse-submodules` on the `dev` branch:

```bash
git clone --recurse-submodules -b dev https://github.com
cd network
git submodule foreach 'git checkout dev'
```

If you already cloned the repository without submodules, initialize them with:

```bash
git submodule update --init --recursive
git submodule foreach 'git checkout dev'
```

### Development Rules (`dev` branch)

1. **Never commit directly to `main`.** All development happens on the **`dev`** branch (or feature branches created from `dev`) in both the root repository and each submodule.
2. **Avoid Detached HEAD:** Before editing files in a submodule, ensure it is checked out on `dev`:
   ```bash
   git submodule foreach 'git checkout dev'
   ```
3. **Committing changes:**
   - Commit and push your changes inside the modified submodule(s) to `origin/dev` first.
   - Then commit and push the updated submodule pointer in the root `network` repository on `dev`.
4. **Pulling the latest changes across all modules:**
   ```bash
   git pull origin dev
   git submodule update --remote --merge
   ```



## Quick start

You need a JDK 25 (Gradle finds it, or use `JAVA_HOME`). Nothing else is installed: the build runs through
the Gradle wrapper.

```
./gradlew :lobby:runServer          # a server in development mode, type "stop" to stop it
./gradlew runNetworkDev             # every server at once, "stop" or Ctrl+C stops them all
./gradlew buildNetwork              # build and test everything, jars in build/network-jars/
./gradlew test                      # only the tests
./gradlew spotlessApply             # format the sources (checked by `build`)
```

`runServer` runs in `run/<module>` (worlds and logs are there; `./gradlew cleanNetworkRuntime` deletes them)
and listens on 25565 (`lobby`), 25566 (`alpha`), 25567 (`beta`) and 25568 (`sandbox`). The jars of `buildNetwork` run on
their own:

```
java --enable-native-access=ALL-UNNAMED -jar build/network-jars/lobby-0.0.0-dev.jar
```

`--enable-native-access` silences the JDK warning about the Zstandard library the world storage loads.

In a terminal the jar gives you an interactive console with Tab completion (`help`, `status`, `list`, `kick`, ...), see
[docs/api/CONSOLE.md](docs/api/CONSOLE.md). Gradle does not give a server a terminal, so `runServer` and
`runNetworkDev` run the lines you type as commands, without completion.

## Configuration of a server

Environment variables, read at start:

| Variable | Default | |
|---|---|---|
| `SERVER_HOST` | `0.0.0.0` | address to listen on |
| `SERVER_PORT` | `25565` | port to listen on |
| `VELOCITY_SECRET` | none | modern forwarding secret of the proxy. Without it players authenticate against Mojang directly (a warning is logged): only right for local development |
| `WORLD_DIR` | `world` | directory of the world, see [WORLDS.md](docs/api/WORLDS.md) |
| `LOG_DIR` | `logs` | where `latest.log` and the `archived/` logs go |
| `LOG_LEVEL` | `INFO` | log level of everything but Minestom's own logger |

The system property `-Dminestom.development=true` turns Velocity forwarding off (`runServer` sets it).
A server stops cleanly on `stop` typed in its [console](docs/api/CONSOLE.md), SIGTERM and Ctrl+C: worlds are saved first.

## What a server logs

Console lines show the time, the level and the component (`lobby`, `world`); `logs/latest.log` also has the
thread and the full logger name (`pyrocube.lobby`). At `INFO`, in order:

```
Starting lobby on Java 25.0.3 in /srv/lobby
Opened world /srv/lobby/world (minecraft:overworld) in 109 ms: autosave every 5 min
lobby listening on 0.0.0.0:25565 (1135 ms)
Steve joined (1 online)
Steve left
Console command: say hello            (and "Unknown command: ..." / "Invalid syntax: ..." as warnings)
Stop requested from the console       (only when stopped with "stop")
Stopping lobby
Saving and closing world /srv/lobby/world (minecraft:overworld)
Closed world /srv/lobby/world (minecraft:overworld) in 9 ms: 12 chunks loaded, 4 saved
lobby stopped after 2:03:11
```

What goes wrong is logged at `ERROR` with the world or server it concerns: `Could not open world <dir> (<dimension>)`,
`Autosave of world ... failed`, `<server> failed to start`, `failed after starting`, `failed to save a world`. `LOG_LEVEL=DEBUG`
adds every autosave and its duration.

## Writing a server

```java
public final class LobbyServer extends PyroServer {
    private LobbyServer() { super("lobby"); }

    @Override
    protected void onInitialize() {
        InstanceContainer world = openWorld(DimensionType.OVERWORLD).instance(); // saved and closed for you
        world.setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
        // events, commands (a ConsoleCommand only the console can run, see docs/api/CONSOLE.md), ...
    }

    public static void main(String[] args) { new LobbyServer().start(); }
}
```

A new server is a module with `id("network.minestom-server")` and a `mainClass` in its `build.gradle.kts` (copy
`lobby`), added to `settings.gradle.kts`. Everything about worlds (configuration, players, custom blocks and
entities, backup, upgrading Minecraft) is in [docs/api/WORLDS.md](docs/api/WORLDS.md).

## Documentation

* [Architecture](docs/ARCHITECTURE.md): the modules, what each owns, the `ServiceLoader` seams, the lifecycle of a
  server and the path of a world call.
* [Build system](docs/BUILD.md): modules, convention plugins, tasks, versions and how to update them.
* [Worlds api for servers](docs/api/WORLDS.md): `openWorld`, `WorldConfig`, `NbtStore`, `EntityCodec`, backup, verify,
  upgrade, conversion.
* [PUMP world format](docs/pump/README.md): the library behind it, with its
  [usage](docs/pump/USAGE.md), [on-disk format](docs/pump/FORMAT.md), [operations](docs/pump/OPERATIONS.md),
  [architecture](docs/pump/ARCHITECTURE.md), [specification compliance](docs/pump/SPEC_COMPLIANCE.md) and
  [performance](docs/pump/PERFORMANCE.md).
* [Format comparison](docs/format-comparisons.md): PUMP against Anvil (and, historically, Linear).

## License

See [LICENSE](LICENSE).
