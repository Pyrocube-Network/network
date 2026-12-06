package net.pyrocube.core.api.console;

/**
 * The interactive console of a server, with line editing, history and tab completion. Found with a
 * {@link java.util.ServiceLoader}: {@code core:internal} provides it, a server never refers to it.
 * {@link Consoles#open} uses it when there is a terminal and falls back to plain lines when there
 * is not.
 */
public interface ConsoleService {
    /**
     * Opens an interactive console on the terminal this process runs in.
     *
     * @param name the server's name, shown in the prompt
     * @return the console, or {@code null} when the process has no terminal (its input is a pipe or
     *     a file, as under Gradle or a service manager)
     */
    Console open(String name, ConsoleHost host);
}
