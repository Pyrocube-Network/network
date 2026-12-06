# The build system

Gradle with the wrapper (`./gradlew`), Kotlin DSL, a version catalog and three convention plugins in
`buildSrc`. Everything is on JDK 25 through a Gradle toolchain: Gradle uses the JDK 25 it finds
(`JAVA_HOME`, the usual install locations) and does not download one.

## Modules and who may depend on what

| Module | Plugin | Dependencies |
|---|---|---|
| `core:api` | `network.java-common` | `api`: Minestom, slf4j |
| `core:internal` | `network.java-common` | `api`: `core:api`; `implementation`: `core:pump` |
| `core:pump` | `network.java-common` | `api`: Minestom, zstd-jni |
| `lobby`, `skyblock`, `mmorpg` | `network.minestom-server` | `compileOnly`: `core:api`; `runtimeOnly`: `core:internal`, logback; `implementation`: Minestom |
| `proxy-plugin` | `network.velocity-plugin` | `compileOnly`: Velocity api, `core:api` |

The rule that matters: **a server compiles against `core:api` only.** `core:internal` (and through it
`core:pump`) is `runtimeOnly`, so a server cannot import a pump class, and the world storage can change
without touching a server. `core:api` finds its implementation with a `ServiceLoader`
(`META-INF/services/net.pyrocube.core.api.world.WorldService` in `core:internal`).

## Convention plugins (`buildSrc/src/main/kotlin`)

| Plugin | Does |
|---|---|
| `network.java-common` | `java-library` on the JDK 25 toolchain; the version of the module (`version.<module>` in `gradle.properties`, `dev` if absent); Spotless (google-java-format, AOSP style); JUnit 6 on every module; every `Test` task uses the JUnit platform, `--enable-native-access=ALL-UNNAMED` and prints the full exception of a failure |
| `network.minestom-server` | on top of the above: the dependencies of the table, a shadow jar in `build/network-jars` (minimized, keeping the api, internal, pump, zstd, slf4j and logback classes that are found by name or by `ServiceLoader`; `ServiceLoader` files of several jars are merged, otherwise a provider is lost), the `runServer` and `writeLaunch` tasks; the start scripts and distribution archives of the `application` plugin are disabled, the shadow jar is the deliverable |
| `network.velocity-plugin` | the Velocity api, the shadow jar |

A new module needs only its plugin and its `build.gradle.kts`; the tests, the formatting and the version come with the plugin.

## Tasks

| Task | |
|---|---|
| `./gradlew build` | compile, format check, test, jars of every module |
| `./gradlew buildNetwork` | `build` of every module; the deployable jars are in `build/network-jars/` |
| `./gradlew test` | the tests (the performance tests are excluded) |
| `./gradlew spotlessApply` | formats `src/main/java` of every module. `spotlessCheck` runs as part of `check`/`build`, **not** on every compile |
| `./gradlew :<server>:runServer` | the server in development mode, in `run/<server>` (no terminal under Gradle: the lines you type run as commands, `stop` stops it; for Tab completion run the jar, see [CONSOLE.md](api/CONSOLE.md)) |
| `./gradlew runNetworkDev` | every server at once, in `run/<server>`, from one task: their output appears live in the one terminal, what you type goes to all of them and `stop` (or Ctrl+C) stops them all, saving their worlds. Needs no particular number of Gradle workers |
| `./gradlew cleanNetworkRuntime` | deletes `run/` (development worlds and logs) |
| `./gradlew :core:pump:perfTest` | the PUMP performance suite, reports in `core/pump/build/perf/`; never cached |
| `./gradlew :core:pump:convertWorld`, `verifyWorld`, `dumpStateTable` | the world tools, see [OPERATIONS.md](pump/OPERATIONS.md) |

### How `runNetworkDev` works

It is not a set of `runServer` tasks, which would block one worker each and, because Gradle holds back the
console output of all but one of the tasks that run together (for about 30 seconds), show only one server's
log. Each server project has a `writeLaunch` task that writes the command of its `runServer` (java, JVM
arguments, classpath, main class, environment) to `build/launch/<server>.txt`, in the project that can
resolve its classpath. `runNetworkDev` (`buildSrc/.../RunNetwork.kt`) reads those files and starts every
server through Gradle's process api, one thread each, so Gradle aborts them when the build is cancelled.
A server that is added with the `network.minestom-server` plugin is part of it automatically.

## Speed

`gradle.properties` turns on the build cache, the configuration cache and parallel execution, and gives
the daemon 2 GB. Every task, `runServer` and `runNetworkDev` included, works with the configuration cache. Use
`--no-build-cache` when you want tests to really run again: a test whose inputs did not change is
otherwise served from the cache.

## Dependencies

All versions are in `gradle/libs.versions.toml`, and nowhere else: the plugins read it through
`libs`, including the google-java-format version Spotless uses. The Gradle version is in
`gradle/wrapper/gradle-wrapper.properties`.

Some are held back on purpose, so that a routine update does not move them:

| | Why |
|---|---|
| `slf4j` 2.0.x | the 2.1 line is still alpha |
| `junit` 6.1.x | the 6.2 line is still a milestone |
| `velocity` | a release (4.3.1), not a `-SNAPSHOT` |

### Updating

1. Look up the latest release, for example
   `curl -s https://repo.maven.apache.org/maven2/net/minestom/minestom/maven-metadata.xml | grep -o '<release>[^<]*'`.
   Plugins: `https://plugins.gradle.org/m2/<group path>/<id>.gradle.plugin/maven-metadata.xml`; Velocity:
   `https://repo.papermc.io/repository/maven-public/com/velocitypowered/velocity-api/maven-metadata.xml`.
2. Edit `gradle/libs.versions.toml`. Change one of Gradle, Minestom, zstd-jni at a time: Minestom and zstd-jni
   are what the world storage is written against.
3. `./gradlew spotlessApply build --no-build-cache` (a new google-java-format can reformat sources).
4. Start a server from its jar and stop it with `stop` (see [the README](../README.md#quick-start)), and
   for Minestom or zstd-jni also `./gradlew :core:pump:perfTest`.

The Gradle wrapper, with its checksum (`-L`: the checksum URL redirects, and a redirect page written
into `gradle-wrapper.properties` makes the wrapper unusable):

```
SHA=$(curl -sL https://services.gradle.org/distributions/gradle-<version>-bin.zip.sha256)
./gradlew wrapper --gradle-version=<version> --distribution-type=bin --gradle-distribution-sha256-sum=$SHA
```

A new Minestom changes block state and biome ids: worlds must be migrated, see
[OPERATIONS.md](pump/OPERATIONS.md#4-moving-a-world-to-a-newer-minestom).

## Known gaps

* `proxy-plugin` has no code. Its jar is empty on purpose: `core:api` exports Minestom and `core:internal`
  is the Minestom servers' runtime, neither belongs in a Velocity plugin. When the plugin needs shared
  code (the logger, say), move that code out of `core:api` into a module without Minestom.
* No dependency verification or locking (`gradle/verification-metadata.xml`), no CI configuration.
* Spotless formats `src/main`, not `src/test`.
