package net.pyrocube.core.api.server;

import java.time.Duration;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.flattener.ComponentFlattener;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.CommandManager;
import net.minestom.server.command.CommandSender;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.Argument;
import net.minestom.server.command.builder.arguments.ArgumentType;
import net.minestom.server.command.builder.suggestion.Suggestion;
import net.minestom.server.command.builder.suggestion.SuggestionEntry;
import net.minestom.server.entity.Player;
import net.pyrocube.core.api.console.ConsoleCommand;
import net.pyrocube.core.api.console.ConsoleHost.Candidate;
import net.pyrocube.core.api.console.ConsoleHost.Completion;
import net.pyrocube.core.api.world.World;

/** The commands every server has in its console, and what the console completes them with. */
final class ServerCommands {
    private ServerCommands() {}

    static void register(CommandManager commands, Server server) {
        commands.register(
                stop(server),
                help(commands),
                list(),
                status(server),
                saveAll(server),
                say(),
                kick());
    }

    private static ConsoleCommand stop(Server server) {
        final ConsoleCommand command =
                new ConsoleCommand("stop", "Saves the worlds and stops the server");
        command.setDefaultExecutor((sender, context) -> server.stop());
        return command;
    }

    private static ConsoleCommand help(CommandManager commands) {
        final ConsoleCommand command =
                new ConsoleCommand("help", "Lists the commands, or shows how to use one", "?");
        final Argument<String> name =
                ArgumentType.Word("command")
                        .setSuggestionCallback((sender, context, suggestion) ->
                                visibleNames(commands, sender)
                                        .forEach(n -> suggestion.addEntry(new SuggestionEntry(n))));
        command.setDefaultExecutor((sender, context) -> {
            final List<Command> visible = visible(commands, sender);
            final int width = visible.stream().mapToInt(c -> c.getName().length()).max().orElse(0);
            sender.sendMessage("Commands (help <command> shows how to use one):");
            for (Command c : visible) {
                sender.sendMessage(
                        "  "
                                + c.getName()
                                + " ".repeat(width - c.getName().length() + 2)
                                + describe(c));
            }
        });
        command.addSyntax(
                (sender, context) -> {
                    final Command found = commands.getCommand(context.get(name));
                    if (found == null || !visible(commands, sender).contains(found)) {
                        sender.sendMessage("Unknown command: " + context.get(name));
                        return;
                    }
                    sender.sendMessage(found.getName() + ": " + describe(found));
                    found.getSyntaxesStrings().forEach(syntax -> sender.sendMessage("  " + syntax));
                },
                name);
        return command;
    }

    private static ConsoleCommand list() {
        final ConsoleCommand command =
                new ConsoleCommand("list", "Lists the players that are online");
        command.setDefaultExecutor((sender, context) -> {
            final Collection<Player> players =
                    MinecraftServer.getConnectionManager().getOnlinePlayers();
            sender.sendMessage(
                    players.size()
                            + " player(s) online"
                            + (players.isEmpty()
                                    ? ""
                                    : ": "
                                            + players.stream()
                                                    .map(Player::getUsername)
                                                    .sorted()
                                                    .collect(Collectors.joining(", "))));
        });
        return command;
    }

    private static ConsoleCommand status(Server server) {
        final ConsoleCommand command =
                new ConsoleCommand("status", "Shows uptime, players, worlds and memory");
        command.setDefaultExecutor((sender, context) -> {
            final Runtime runtime = Runtime.getRuntime();
            final Duration up = server.uptime();
            sender.sendMessage(
                    server.name()
                            + ": up "
                            + String.format(
                                    "%d:%02d:%02d",
                                    up.toHours(), up.toMinutesPart(), up.toSecondsPart())
                            + ", "
                            + MinecraftServer.getConnectionManager().getOnlinePlayerCount()
                            + " player(s), "
                            + server.worlds().size()
                            + " world(s)");
            sender.sendMessage(
                    "memory: "
                            + (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
                            + " of "
                            + runtime.maxMemory() / (1024 * 1024)
                            + " MiB, java "
                            + Runtime.version());
        });
        return command;
    }

    private static ConsoleCommand saveAll(Server server) {
        final ConsoleCommand command = new ConsoleCommand("save-all", "Saves every world now");
        command.setDefaultExecutor((sender, context) -> {
            final List<World> worlds = server.worlds();
            if (worlds.isEmpty()) {
                sender.sendMessage("There is no world to save");
                return;
            }
            final long began = System.nanoTime();
            CompletableFuture.allOf(
                            worlds.stream().map(World::save).toArray(CompletableFuture[]::new))
                    .whenComplete((ignored, failure) ->
                            sender.sendMessage(
                                    failure == null
                                            ? "Saved "
                                                    + worlds.size()
                                                    + " world(s) in "
                                                    + (System.nanoTime() - began) / 1_000_000
                                                    + " ms"
                                            : "Saving failed: " + failure));
        });
        return command;
    }

    private static ConsoleCommand say() {
        final ConsoleCommand command = new ConsoleCommand("say", "Sends a message to every player");
        final Argument<String[]> message = ArgumentType.StringArray("message");
        command.setDefaultExecutor(
                (sender, context) -> sender.sendMessage("Usage: say <message...>"));
        command.addSyntax(
                (sender, context) -> {
                    final String text = "[Server] " + String.join(" ", context.get(message));
                    MinecraftServer.getConnectionManager()
                            .getOnlinePlayers()
                            .forEach(p -> p.sendMessage(Component.text(text)));
                    sender.sendMessage(text);
                },
                message);
        return command;
    }

    private static ConsoleCommand kick() {
        final ConsoleCommand command =
                new ConsoleCommand("kick", "Disconnects a player, with an optional reason");
        final Argument<String> player =
                ArgumentType.Word("player")
                        .setSuggestionCallback((sender, context, suggestion) ->
                                MinecraftServer.getConnectionManager()
                                        .getOnlinePlayers()
                                        .forEach(p ->
                                                suggestion.addEntry(
                                                        new SuggestionEntry(p.getUsername()))));
        final Argument<String[]> reason = ArgumentType.StringArray("reason");
        command.setDefaultExecutor(
                (sender, context) -> sender.sendMessage("Usage: kick <player> [reason...]"));
        command.addSyntax(
                (sender, context) -> kick(sender, context.get(player), "Kicked by an operator"),
                player);
        command.addSyntax(
                (sender, context) ->
                        kick(sender, context.get(player), String.join(" ", context.get(reason))),
                player,
                reason);
        return command;
    }

    private static void kick(CommandSender sender, String name, String reason) {
        final Player player =
                MinecraftServer.getConnectionManager().getOnlinePlayerByUsername(name);
        if (player == null) {
            sender.sendMessage("No player named " + name + " is online");
            return;
        }
        player.kick(Component.text(reason));
        sender.sendMessage("Kicked " + player.getUsername() + ": " + reason);
    }

    /**
     * What to offer for the end of {@code line}: the command names for the first word, otherwise
     * what Minestom suggests for the argument being typed (the same engine players' Tab uses).
     */
    static Completion complete(CommandManager commands, CommandSender sender, String line) {
        if (line.indexOf(' ') < 0) {
            final List<Candidate> names =
                    visible(commands, sender).stream()
                            .flatMap(c ->
                                    java.util.Arrays.stream(c.getNames())
                                            .map(n -> new Candidate(n, describe(c))))
                            .sorted(Comparator.comparing(Candidate::value))
                            .toList();
            return new Completion(0, names);
        }
        final Suggestion suggestion = commands.parseCommand(sender, line).suggestion(sender);
        if (suggestion == null) return Completion.NONE;
        // Minestom counts from the "/" a player's chat line starts with; the console line has none
        return new Completion(
                suggestion.getStart() - 1,
                suggestion.getEntries().stream()
                        .map(e ->
                                new Candidate(
                                        e.getEntry(),
                                        e.getTooltip() == null ? null : plain(e.getTooltip())))
                        .toList());
    }

    // ---------------------------------------------------------------------------------------
    // Completion
    // ---------------------------------------------------------------------------------------

    /** The commands {@code sender} may use, by name. */
    private static List<Command> visible(CommandManager commands, CommandSender sender) {
        return commands.getCommands().stream()
                .filter(c -> c.getCondition() == null || c.getCondition().canUse(sender, ""))
                .sorted(Comparator.comparing(Command::getName))
                .toList();
    }

    private static List<String> visibleNames(CommandManager commands, CommandSender sender) {
        return visible(commands, sender).stream()
                .flatMap(c -> java.util.Arrays.stream(c.getNames()))
                .sorted()
                .toList();
    }

    private static String describe(Command command) {
        return command instanceof ConsoleCommand c ? c.description() : "";
    }

    private static String plain(Component component) {
        final StringBuilder text = new StringBuilder();
        ComponentFlattener.basic().flatten(component, text::append);
        return text.toString();
    }

    /** What the commands need to know about the server. */
    interface Server {
        String name();

        Duration uptime();

        List<World> worlds();

        void stop();
    }
}
