package net.pyrocube.core.api.console;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;

/** Runs the lines read from standard input: for a process without a terminal. */
final class PlainConsole implements Console {
    private final Thread thread;

    private PlainConsole(String name, ConsoleHost host) {
        thread =
                new Thread(
                        () -> read(new BufferedReader(new InputStreamReader(System.in)), host),
                        name + "-console");
        thread.setDaemon(true);
        thread.start();
    }

    static Console start(String name, ConsoleHost host) {
        return new PlainConsole(name, host);
    }

    /** Runs each non-blank line until the input ends. The end of the input is not a stop. */
    static void read(BufferedReader in, ConsoleHost host) {
        try {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                line = line.strip();
                if (!line.isEmpty()) host.execute(line);
            }
        } catch (IOException ignored) {
            // the console is gone, the server is not
        }
    }

    @Override
    public void close() {
        thread.interrupt(); // a read of System.in does not end, the daemon thread dies with the
        // process
    }
}
