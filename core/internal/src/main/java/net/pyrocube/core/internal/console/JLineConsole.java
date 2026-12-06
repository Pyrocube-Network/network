package net.pyrocube.core.internal.console;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import net.pyrocube.core.api.console.Console;
import net.pyrocube.core.api.console.ConsoleHost;
import net.pyrocube.core.api.console.ConsoleHost.Completion;
import net.pyrocube.core.api.log.Log;
import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.UserInterruptException;
import org.jline.terminal.Terminal;
import org.slf4j.Logger;

/**
 * A prompt with line editing, history and Tab completion. Ctrl+C stops the server, Ctrl+D closes
 * the console and leaves the server running.
 *
 * <p>Everything the server prints to standard output (its log) is written above the prompt, so the
 * line being typed is never cut in two.
 */
final class JLineConsole implements Console {
    private static final Logger LOG = Log.of("console");

    private final Terminal terminal;
    private final LineReader reader;
    private final PrintStream stdout;
    private final PrintStream replaced;
    private final AtomicBoolean closed = new AtomicBoolean();

    private JLineConsole(Terminal terminal, String name, ConsoleHost host, boolean redirectStdout) {
        this.terminal = terminal;
        this.reader =
                LineReaderBuilder.builder()
                        .terminal(terminal)
                        .appName(name)
                        .completer(completer(host))
                        .build();
        this.stdout = System.out;
        if (redirectStdout) {
            replaced = new PrintStream(new Above(reader), true, StandardCharsets.UTF_8);
            System.setOut(replaced);
        } else {
            replaced = null;
        }
        final Thread thread = new Thread(() -> read(name + "> ", host), name + "-console");
        thread.setDaemon(true);
        thread.start();
    }

    static JLineConsole start(
            Terminal terminal, String name, ConsoleHost host, boolean redirectStdout) {
        return new JLineConsole(terminal, name, host, redirectStdout);
    }

    private void read(String prompt, ConsoleHost host) {
        try {
            while (!closed.get()) {
                final String line = reader.readLine(prompt).strip();
                if (!line.isEmpty()) host.execute(line);
            }
        } catch (UserInterruptException e) { // Ctrl+C
            host.stop();
        } catch (EndOfFileException e) { // Ctrl+D, or the terminal went away
            if (!closed.get())
                LOG.info("Console closed, the server keeps running (Ctrl+C stops it)");
        } catch (RuntimeException e) {
            if (!closed.get()) LOG.warn("The console failed and stops reading", e);
        } finally {
            close();
        }
    }

    /** What to offer for the word at the cursor, as the server's commands see it. */
    static Completer completer(ConsoleHost host) {
        return (reader, line, candidates) -> {
            final String typed = line.line().substring(0, line.cursor());
            final Completion completion;
            try {
                completion = host.complete(typed);
            } catch (RuntimeException e) {
                LOG.debug("No completion for '{}'", typed, e);
                return;
            }
            // JLine replaces the word at the cursor; the server's text starts at completion.start()
            final int wordStart = line.cursor() - line.wordCursor();
            if (completion.start() < wordStart) return; // starts before the word: not expressible
            final String between = typed.substring(wordStart, completion.start());
            for (ConsoleHost.Candidate c : completion.candidates()) {
                candidates.add(
                        new Candidate(
                                between + c.value(),
                                c.value(),
                                null,
                                c.description(),
                                null,
                                null,
                                true));
            }
        };
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        if (replaced != null && System.out == replaced) System.setOut(stdout);
        try {
            terminal.close(); // gives the terminal back as it was, and ends a read in progress
        } catch (IOException ignored) {
            // nothing else to do with it
        }
    }

    /** Standard output, a line at a time, above the prompt. */
    private static final class Above extends OutputStream {
        private final LineReader reader;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();

        Above(LineReader reader) {
            this.reader = reader;
        }

        @Override
        public synchronized void write(int b) {
            if (b == '\n') {
                reader.printAbove(line.toString(StandardCharsets.UTF_8).stripTrailing());
                line.reset();
            } else {
                line.write(b);
            }
        }

        @Override
        public synchronized void write(byte[] bytes, int offset, int length) {
            for (int i = offset; i < offset + length; i++) write(bytes[i]);
        }
    }
}
