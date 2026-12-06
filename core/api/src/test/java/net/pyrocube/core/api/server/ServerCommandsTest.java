package net.pyrocube.core.api.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.CommandManager;
import net.minestom.server.command.CommandSender;
import net.minestom.server.command.ConsoleSender;
import net.minestom.server.command.builder.CommandResult;
import net.minestom.server.command.builder.condition.CommandCondition;
import net.minestom.server.tag.TagHandler;
import net.pyrocube.core.api.console.ConsoleCommand;
import net.pyrocube.core.api.console.ConsoleHost.Candidate;
import net.pyrocube.core.api.console.ConsoleHost.Completion;
import net.pyrocube.core.api.world.World;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ServerCommandsTest {
    /** The console, remembering what the commands tell it. */
    private static final class Recorder extends ConsoleSender {
        final List<String> said = new ArrayList<>();

        @Override
        public void sendMessage(String message) {
            said.add(message);
        }

        @Override
        public void sendMessage(Component message) {
            said.add(message.toString());
        }
    }

    /** A sender that is not the console, as a player is. */
    private static final class Stranger implements CommandSender {
        private final TagHandler tags = TagHandler.newHandler();

        @Override
        public TagHandler tagHandler() {
            return tags;
        }

        @Override
        public Identity identity() {
            return Identity.nil();
        }
    }

    private static final class Fake implements ServerCommands.Server {
        int stops;

        @Override
        public String name() {
            return "fake";
        }

        @Override
        public Duration uptime() {
            return Duration.ofSeconds(3725);
        }

        @Override
        public List<World> worlds() {
            return List.of();
        }

        @Override
        public void stop() {
            stops++;
        }
    }

    private final Recorder console = new Recorder();
    private final Fake server = new Fake();
    private CommandManager commands;

    @BeforeAll
    static void bootstrap() {
        MinecraftServer.init();
    }

    @BeforeEach
    void register() {
        commands = new CommandManager();
        ServerCommands.register(commands, server);
    }

    private List<String> run(String line) {
        console.said.clear();
        final CommandResult result = commands.execute(console, line);
        assertEquals(CommandResult.Type.SUCCESS, result.getType(), line + " -> " + result.getType());
        return List.copyOf(console.said);
    }

    private List<String> offered(String line) {
        return ServerCommands.complete(commands, console, line).candidates().stream().map(Candidate::value).toList();
    }

    @Test
    void stopAsksTheServerToStop() {
        run("stop");
        assertEquals(1, server.stops);
    }

    @Test
    void statusSaysHowLongTheServerHasRun() {
        final List<String> lines = run("status");
        assertTrue(lines.get(0).startsWith("fake: up 1:02:05, 0 player(s), 0 world(s)"), lines.toString());
        assertTrue(lines.get(1).startsWith("memory: "), lines.toString());
    }

    @Test
    void listAndSaveAllAndSayWorkWithoutPlayersOrWorlds() {
        assertEquals(List.of("0 player(s) online"), run("list"));
        assertEquals(List.of("There is no world to save"), run("save-all"));
        assertEquals(List.of("[Server] hello there"), run("say hello there"));
        assertEquals(List.of("Usage: say <message...>"), run("say"));
    }

    @Test
    void kickSaysWhenNobodyIsThere() {
        assertEquals(List.of("No player named ghost is online"), run("kick ghost"));
        assertEquals(List.of("No player named ghost is online"), run("kick ghost being rude"));
        assertEquals(List.of("Usage: kick <player> [reason...]"), run("kick"));
    }

    @Test
    void helpListsTheCommandsAndExplainsOne() {
        final List<String> all = run("help");
        assertEquals("Commands (help <command> shows how to use one):", all.get(0));
        for (String name : List.of("help", "kick", "list", "save-all", "say", "status", "stop")) {
            assertTrue(all.stream().anyMatch(line -> line.strip().startsWith(name + " ")), name + " in " + all);
        }
        final List<String> kick = run("help kick");
        assertEquals("kick: Disconnects a player, with an optional reason", kick.get(0));
        assertTrue(kick.stream().anyMatch(line -> line.contains("kick Word<player>")), kick.toString());
        assertEquals(List.of("Unknown command: nothing"), run("help nothing"));
        assertEquals(all, run("?"), "? is an alias");
    }

    @Test
    void theFirstWordCompletesToTheCommandNames() {
        final Completion all = ServerCommands.complete(commands, console, "");
        assertEquals(0, all.start());
        assertEquals(List.of("?", "help", "kick", "list", "save-all", "say", "status", "stop"), offered(""));
        assertTrue(all.candidates().contains(new Candidate("stop", "Saves the worlds and stops the server")));
    }

    @Test
    void argumentsCompleteWithWhatMinestomSuggests() {
        assertEquals(5, ServerCommands.complete(commands, console, "help s").start(), "where the word starts");
        assertEquals(10, ServerCommands.complete(commands, console, "help kick x").start());
        final List<String> names = offered("help s");
        assertTrue(names.containsAll(List.of("save-all", "say", "status", "stop")), names.toString());
        assertEquals(List.of(), offered("say "), "free text has nothing to suggest");
        assertEquals(List.of(), offered("kick "), "nobody is online");
    }

    @Test
    void aServerAddsItsOwnConsoleCommandsAndPlayersDoNotSeeThem() {
        final ConsoleCommand reload = new ConsoleCommand("reload", "Reloads the settings", "rl");
        reload.setDefaultExecutor((sender, context) -> sender.sendMessage("reloaded"));
        commands.register(reload);

        assertEquals(List.of("reloaded"), run("reload"));
        assertEquals(List.of("reloaded"), run("rl"));
        assertTrue(offered("re").containsAll(List.of("reload")));
        assertTrue(offered("r").contains("rl"), "aliases complete too");

        final CommandCondition condition = reload.getCondition();
        assertTrue(condition.canUse(console, ""));
        assertFalse(condition.canUse(new Stranger(), ""), "only the console may use it");
    }
}
