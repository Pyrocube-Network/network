package net.pyrocube.core.api.console;

import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import net.pyrocube.core.api.log.Log;
import org.slf4j.Logger;

/** Opens the console of a server. */
public final class Consoles {
    private static final Logger LOG = Log.of("console");

    private Consoles() {}

    /**
     * Opens the best console there is: the interactive one when the process has a terminal and
     * {@code core:internal} is on the runtime classpath, otherwise one that runs the lines read
     * from standard input (no editing, no completion).
     */
    public static Console open(String name, ConsoleHost host) {
        try {
            for (ConsoleService service : ServiceLoader.load(ConsoleService.class)) {
                final Console console = service.open(name, host);
                if (console != null) return console;
            }
        } catch (RuntimeException | ServiceConfigurationError | LinkageError e) {
            LOG.warn(
                    "The interactive console is not available, reading plain lines: {}",
                    e.toString());
        }
        return PlainConsole.start(name, host);
    }
}
