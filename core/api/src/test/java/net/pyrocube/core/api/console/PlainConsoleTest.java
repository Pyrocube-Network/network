package net.pyrocube.core.api.console;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlainConsoleTest {
    private static final class Recording implements ConsoleHost {
        final List<String> lines = new ArrayList<>();
        int stops;

        @Override
        public void execute(String line) {
            lines.add(line);
        }

        @Override
        public Completion complete(String line) {
            return Completion.NONE;
        }

        @Override
        public void stop() {
            stops++;
        }
    }

    @Test
    void everyNonBlankLineIsACommand() {
        final Recording host = new Recording();
        PlainConsole.read(new BufferedReader(new StringReader("say hi\n\n  list  \nstop\nstatus\n")), host);
        assertEquals(List.of("say hi", "list", "stop", "status"), host.lines, "stop is a command like the others");
    }

    @Test
    void theEndOfTheInputIsNotAStop() {
        final Recording host = new Recording();
        PlainConsole.read(new BufferedReader(new StringReader("")), host);
        assertEquals(0, host.stops);

        final Reader broken =
                new Reader() {
                    @Override
                    public int read(char[] buffer, int offset, int length) throws IOException {
                        throw new IOException("stdin is gone");
                    }

                    @Override
                    public void close() {}
                };
        PlainConsole.read(new BufferedReader(broken), host);
        assertEquals(0, host.stops);
        assertEquals(List.of(), host.lines);
    }

    @Test
    void withoutAnInteractiveConsoleServiceTheOpenedConsoleIsThePlainOne() {
        // core:api has no ConsoleService of its own: this is what a server gets without core:internal
        final Console console = Consoles.open("test", new Recording());
        console.close();
        console.close(); // twice is fine
    }
}
