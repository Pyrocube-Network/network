package net.pyrocube.core.api.console;

import net.minestom.server.command.ConsoleSender;
import net.minestom.server.command.builder.Command;

/**
 * A command that only the console can run: players do not see it, and it is not offered to them.
 * Register it like any Minestom command, {@code MinecraftServer.getCommandManager().register(...)};
 * its arguments and their suggestions (what the console completes with Tab) are Minestom's.
 *
 * <p>Its description is what the {@code help} command shows.
 */
public class ConsoleCommand extends Command {
    private final String description;

    public ConsoleCommand(String name, String description, String... aliases) {
        super(name, aliases);
        this.description = description;
        setCondition((sender, input) -> sender instanceof ConsoleSender);
    }

    public String description() {
        return description;
    }
}
