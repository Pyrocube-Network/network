package net.pyrocube.core.internal.console;

import java.io.IOException;
import net.pyrocube.core.api.console.Console;
import net.pyrocube.core.api.console.ConsoleHost;
import net.pyrocube.core.api.console.ConsoleService;
import net.pyrocube.core.api.log.Log;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.slf4j.Logger;

/** The interactive console, on the terminal of the process, built with JLine. */
public final class JLineConsoleService implements ConsoleService {
    private static final Logger LOG = Log.of("console");

    @Override
    public Console open(String name, ConsoleHost host) {
        final java.io.Console system = System.console();
        if (system == null || !system.isTerminal())
            return null; // a pipe, a file, Gradle, a service
        try {
            final Terminal terminal = TerminalBuilder.builder().system(true).dumb(false).build();
            if (terminal.getType()
                    .startsWith(Terminal.TYPE_DUMB)) { // no cursor control: nothing to edit with
                terminal.close();
                return null;
            }
            return JLineConsole.start(terminal, name, host, true);
        } catch (IOException | RuntimeException | LinkageError e) {
            LOG.warn("No interactive console, reading plain lines: {}", e.toString());
            return null;
        }
    }
}
