package net.pyrocube.core.api.server;

import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.CommandSender;
import net.minestom.server.command.builder.CommandResult;
import net.minestom.server.registry.RegistryKey;
import net.minestom.server.world.DimensionType;
import net.pyrocube.core.api.console.Console;
import net.pyrocube.core.api.console.ConsoleHost;
import net.pyrocube.core.api.console.Consoles;
import net.pyrocube.core.api.log.Log;
import net.pyrocube.core.api.world.World;
import net.pyrocube.core.api.world.WorldConfig;
import net.pyrocube.core.api.world.Worlds;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Base of every Minestom server of the network: the initialization they all share, so a server only
 * says what is specific to it.
 *
 * <p>{@link #start()} reads the environment, initialises Minestom, runs {@link #onInitialize()},
 * then starts listening:
 *
 * <ul>
 *   <li>{@code SERVER_HOST} (default {@code 0.0.0.0}) and {@code SERVER_PORT} (default {@code
 *       25565}), where to listen.
 *   <li>{@code VELOCITY_SECRET}, the modern forwarding secret of the proxy. Without it players
 *       authenticate against Mojang directly and a warning is logged, which is only right for local
 *       development. Ignored when the {@code minestom.development} system property is true.
 * </ul>
 *
 * <p>The server has a console. On a terminal it is interactive, with line editing, history and Tab
 * completion of commands and their arguments; without one (a pipe, Gradle, a service manager) the
 * lines read from stdin are run as commands. Its commands are Minestom commands: {@code help},
 * {@code stop}, {@code list}, {@code status}, {@code save-all}, {@code say} and {@code kick} come
 * with every server, and a server adds its own with {@link
 * net.pyrocube.core.api.console.ConsoleCommand}. A shutdown hook calls {@link #stop()}, so SIGTERM
 * and Ctrl+C stop the server cleanly.
 *
 * <p>Worlds opened with {@link #openWorld} are saved periodically and, when the server stops, saved
 * and closed after {@link #onStop()} has run.
 */
public abstract class PyroServer {
    private final String name;
    private final Logger log;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final List<World> worlds = new CopyOnWriteArrayList<>();
    private final CommandSender console;
    private volatile Console consoleSession;
    private volatile long startedAt;

    /**
     * @param name short server name, used for the logger ({@code pyrocube.<name>}) and the banner
     */
    protected PyroServer(String name) {
        this.name = name;
        this.log = Log.of(name);
        this.console = new LogSender(log);
    }

    private static int port(String text) {
        try {
            final int port = Integer.parseInt(text);
            if (port >= 0 && port <= 65535) return port;
        } catch (NumberFormatException ignored) {
            // reported below
        }
        throw new IllegalStateException("SERVER_PORT must be a port number, got '" + text + "'");
    }

    /**
     * Server specific setup: instances, events, commands. Runs after Minestom is initialized.
     */
    protected abstract void onInitialize();

    /**
     * Runs after Minecraft server is initialized.
     */
    protected void onPostInitialize() {
    }

    /**
     * Called once when the server stops, before Minestom shuts down.
     */
    protected void onStop() {
    }

    /**
     * Opens a world that lives on disk and keeps it saved: it is autosaved while the server runs
     * and saved and closed when it stops. Call it from {@link #onInitialize()}.
     */
    protected final World openWorld(WorldConfig config) {
        final World world = Worlds.open(config);
        worlds.add(world);
        return world;
    }

    /**
     * {@link #openWorld(WorldConfig)} with the defaults, in the directory named by the {@code
     * WORLD_DIR} environment variable ({@code world} if unset).
     */
    protected final World openWorld(RegistryKey<DimensionType> dimension) {
        return openWorld(WorldConfig.of(Path.of(env("WORLD_DIR", "world")), dimension));
    }

    /**
     * This server's logger.
     */
    protected final Logger log() {
        return log;
    }

    /**
     * Initialises Minestom, runs {@link #onInitialize()} and starts listening.
     */
    public final void start() {
        final long began = System.nanoTime();
        startedAt = began;
        final String host = env("SERVER_HOST", "0.0.0.0");
        final int port = port(env("SERVER_PORT", "25565"));
        final boolean development = Boolean.getBoolean("minestom.development");
        final String secret = development ? "" : env("VELOCITY_SECRET", "");

        log.info(
                "Starting {} on Java {} in {}",
                name,
                Runtime.version(),
                Path.of("").toAbsolutePath());
        final MinecraftServer server;
        if (development) {
            log.info("minestom.development is set: Velocity forwarding disabled");
            server = MinecraftServer.init();
        } else if (secret.isEmpty()) {
            log.warn("VELOCITY_SECRET is not set: players authenticate against Mojang directly");
            server = MinecraftServer.init();
        } else {
            log.info("Velocity modern forwarding enabled");
            server = MinecraftServer.init(new Auth.Velocity(secret));
        }
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, name + "-shutdown"));
        ServerCommands.register(MinecraftServer.getCommandManager(), new Facts());

        try {
            onInitialize();
            server.start(host, port);
        } catch (RuntimeException e) {
            log.error("{} failed to start", name, e);
            throw e;
        }
        log.info(
                "{} listening on {}:{} ({} ms)",
                name,
                host,
                port,
                (System.nanoTime() - began) / 1_000_000);

        consoleSession = Consoles.open(name, host());
        try {
            onPostInitialize();
        } catch (RuntimeException e) {
            log.error("{} failed after starting", name, e);
            throw e;
        }
    }

    /**
     * What the console of this server runs commands and completes with.
     */
    ConsoleHost host() {
        return new ConsoleHost() {
            @Override
            public void execute(String line) {
                log.info("Console command: {}", line);
                final CommandResult result =
                        MinecraftServer.getCommandManager().execute(console, line);
                if (result.getType() == CommandResult.Type.UNKNOWN) {
                    log.warn("Unknown command: {} (help lists the commands)", line);
                } else if (result.getType() == CommandResult.Type.INVALID_SYNTAX) {
                    log.warn("Invalid syntax: {} (help <command> shows how to use it)", line);
                }
            }

            @Override
            public Completion complete(String line) {
                return ServerCommands.complete(MinecraftServer.getCommandManager(), console, line);
            }

            @Override
            public void stop() {
                requestStop();
            }
        };
    }

    /**
     * Stops the process, and with it, through the shutdown hook, this server.
     */
    private void requestStop() {
        log.info("Stop requested from the console");
        System.exit(0);
    }

    /**
     * Stops the server. Safe to call more than once, only the first call does anything.
     */
    public final void stop() {
        if (!stopped.compareAndSet(false, true)) return;
        final Console session = consoleSession;
        if (session != null) session.close(); // the prompt goes, the rest of the log is plain
        log.info("Stopping {}", name);
        try {
            onStop();
        } catch (RuntimeException e) {
            log.error("{} failed while stopping", name, e);
        }
        // last first, so a world opened later (that may depend on an earlier one) closes before it
        for (int i = worlds.size() - 1; i >= 0; i--) {
            try {
                worlds.get(i).close();
            } catch (RuntimeException e) {
                log.error("{} failed to save a world", name, e);
            }
        }
        MinecraftServer.stopCleanly();
        log.info("{} stopped{}", name, startedAt == 0 ? "" : " after " + uptime());
    }

    /**
     * How long the server has been running, as {@code h:mm:ss}.
     */
    private String uptime() {
        final Duration up = Duration.ofNanos(System.nanoTime() - startedAt);
        return String.format("%d:%02d:%02d", up.toHours(), up.toMinutesPart(), up.toSecondsPart());
    }

    /**
     * The environment variable {@code key}, or {@code fallback} when unset or blank.
     */
    protected String env(String key, String fallback) {
        final String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    /**
     * What the built-in commands ask the server.
     */
    private final class Facts implements ServerCommands.Server {
        @Override
        public String name() {
            return name;
        }

        @Override
        public Duration uptime() {
            return startedAt == 0 ? Duration.ZERO : Duration.ofNanos(System.nanoTime() - startedAt);
        }

        @Override
        public List<World> worlds() {
            return List.copyOf(worlds);
        }

        @Override
        public void stop() {
            requestStop();
        }
    }
}
