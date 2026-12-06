package net.pyrocube.core.internal.console;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import net.pyrocube.core.api.console.ConsoleHost;
import net.pyrocube.core.api.console.ConsoleHost.Candidate;
import net.pyrocube.core.api.console.ConsoleHost.Completion;
import org.jline.reader.ParsedLine;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JLineConsoleTest {
    /** A server with a few commands and two players, remembering what the console asks of it. */
    private static class Host implements ConsoleHost {
        final List<String> executed = new CopyOnWriteArrayList<>();
        volatile int stops;

        @Override
        public void execute(String line) {
            executed.add(line);
        }

        @Override
        public Completion complete(String line) {
            if (!line.contains(" ")) {
                return new Completion(
                        0,
                        List.of("help", "kick", "stop", "status").stream()
                                .filter(n -> n.startsWith(line))
                                .map(n -> new Candidate(n, "the " + n + " command"))
                                .toList());
            }
            final int start = line.lastIndexOf(' ') + 1;
            return new Completion(
                    start,
                    List.of("Alice", "Bob").stream()
                            .filter(n -> n.startsWith(line.substring(start)))
                            .map(n -> new Candidate(n, null))
                            .toList());
        }

        @Override
        public void stop() {
            stops++;
        }
    }

    private final Host host = new Host();
    private final ByteArrayOutputStream screen = new ByteArrayOutputStream();
    private PipedOutputStream keyboard;
    private Terminal terminal;
    private JLineConsole console;

    @BeforeEach
    void open() throws IOException {
        open(false);
    }

    private void open(boolean redirectStdout) throws IOException {
        keyboard = new PipedOutputStream();
        terminal =
                TerminalBuilder.builder()
                        .system(false)
                        .type("xterm")
                        .streams(new PipedInputStream(keyboard), screen)
                        .build();
        console = JLineConsole.start(terminal, "test", host, redirectStdout);
    }

    @AfterEach
    void close() {
        console.close();
    }

    private void type(String keys) throws IOException {
        keyboard.write(keys.getBytes(StandardCharsets.UTF_8));
        keyboard.flush();
    }

    /** Waits until the terminal has stopped writing. */
    private void settle() throws InterruptedException {
        for (int last = -1; screen.size() != last; Thread.sleep(150)) last = screen.size();
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100 && !condition.getAsBoolean(); i++) Thread.sleep(50);
        assertTrue(condition.getAsBoolean(), "timed out waiting for " + what);
    }

    @Test
    void aLineIsRunWhenEnterIsPressed() throws Exception {
        type("say hello\r");
        await("the command", () -> !host.executed.isEmpty());
        assertEquals(List.of("say hello"), host.executed);
        type("\r   \rlist\r"); // blank lines are not commands
        await("the second command", () -> host.executed.size() == 2);
        assertEquals(List.of("say hello", "list"), host.executed);
    }

    @Test
    void tabCompletesACommandName() throws Exception {
        type("he\t\r");
        await("the command", () -> !host.executed.isEmpty());
        assertEquals(List.of("help"), host.executed, "he + Tab is help, and the space that follows is not part of the command");
    }

    @Test
    void tabCompletesTheArgumentBeingTyped() throws Exception {
        type("kick Ali\t\r");
        await("the command", () -> !host.executed.isEmpty());
        assertEquals(List.of("kick Alice"), host.executed);
    }

    @Test
    void tabListsWhatIsPossibleWhenSeveralFit() throws Exception {
        type("st\t");
        await("the list", () -> screen.toString(StandardCharsets.UTF_8).contains("the status command"));
        final String text = screen.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("the stop command"), text);
        type("\u0003"); // leave
        await("stop", () -> host.stops == 1);
    }

    @Test
    void ctrlCStopsTheServer() throws Exception {
        type("\u0003");
        await("stop", () -> host.stops == 1);
        assertEquals(List.of(), host.executed);
    }

    @Test
    void ctrlDClosesTheConsoleAndDoesNotStopTheServer() throws Exception {
        type("\u0004");
        Thread.sleep(300);
        assertEquals(0, host.stops);
        console.close(); // already closed by the reader: twice is fine
    }

    @Test
    void whatTheServerPrintsGoesAboveTheLineBeingTyped() throws Exception {
        console.close();
        screen.reset();
        final java.io.PrintStream before = System.out;
        open(true);
        try {
            assertTrue(System.out != before, "standard output is the console's while it is open");
            type("hel");
            await("the typed text", () -> screen.toString(StandardCharsets.UTF_8).contains("hel"));
            settle(); // the echo is still being written
            screen.reset();
            System.out.println("2026 INFO  test - a log line");
            System.out.print("no newline yet");
            System.out.println(" and now there is");
            await("the log", () -> screen.toString(StandardCharsets.UTF_8).contains("and now there is"));
            final String text = screen.toString(StandardCharsets.UTF_8);
            assertTrue(text.contains("2026 INFO  test - a log line"), text);
            assertTrue(
                    text.indexOf("a log line") < text.lastIndexOf("test> hel"),
                    "the prompt and what was typed come back below the log: " + text);
            type("p\r");
            await("the command", () -> !host.executed.isEmpty());
            assertEquals(List.of("help"), host.executed, "the log did not touch the line being typed");
        } finally {
            console.close();
        }
        assertTrue(System.out == before, "standard output is given back");
    }

    @Test
    void theCompleterJoinsTheTextBetweenTheWordAndTheSuggestion() {
        final List<org.jline.reader.Candidate> out = new ArrayList<>();
        final ConsoleHost server =
                new Host() {
                    @Override
                    public Completion complete(String line) {
                        return new Completion(6, List.of(new Candidate("bar", "a bar")));
                    }
                };
        // "x foo:ba" with the cursor at the end: JLine's word is "foo:ba", the suggestion starts at "ba"
        JLineConsole.completer(server).complete(null, parsed("x foo:ba", 8, 6), out);
        assertEquals(1, out.size());
        assertEquals("foo:bar", out.get(0).value());
        assertEquals("bar", out.get(0).displ());
        assertEquals("a bar", out.get(0).descr());
    }

    @Test
    void aSuggestionThatStartsBeforeTheWordIsLeftOut() {
        final List<org.jline.reader.Candidate> out = new ArrayList<>();
        final ConsoleHost server =
                new Host() {
                    @Override
                    public Completion complete(String line) {
                        return new Completion(0, List.of(new Candidate("a b c", null)));
                    }
                };
        JLineConsole.completer(server).complete(null, parsed("a b", 3, 1), out);
        assertEquals(List.of(), out);
    }

    @Test
    void aFailingCompletionOffersNothing() {
        final List<org.jline.reader.Candidate> out = new ArrayList<>();
        final ConsoleHost server =
                new Host() {
                    @Override
                    public Completion complete(String line) {
                        throw new IllegalStateException("the parser broke");
                    }
                };
        JLineConsole.completer(server).complete(null, parsed("x", 1, 1), out);
        assertEquals(List.of(), out);
    }

    @Test
    void theServiceDoesNotOpenWithoutATerminal() {
        assertNull(new JLineConsoleService().open("test", new Host()), "tests run without a terminal");
    }

    private static ParsedLine parsed(String line, int cursor, int wordCursor) {
        return new ParsedLine() {
            @Override
            public String word() {
                return line.substring(cursor - wordCursor, cursor);
            }

            @Override
            public int wordCursor() {
                return wordCursor;
            }

            @Override
            public int wordIndex() {
                return 0;
            }

            @Override
            public List<String> words() {
                return List.of(line.split(" "));
            }

            @Override
            public String line() {
                return line;
            }

            @Override
            public int cursor() {
                return cursor;
            }
        };
    }
}
