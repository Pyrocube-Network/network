package net.pyrocube.core.api.console;

import java.util.List;

/** What a console needs from the server it belongs to. */
public interface ConsoleHost {
    /** Runs a line typed in the console as a command. */
    void execute(String line);

    /** The suggestions for the end of {@code line}, the text before the cursor. Never null. */
    Completion complete(String line);

    /** The user asked to stop the server (Ctrl+C in an interactive console). */
    void stop();

    /**
     * Ways to finish what is being typed.
     *
     * @param start where in the line the suggested text begins
     * @param candidates the suggestions, in the order they are offered
     */
    record Completion(int start, List<Candidate> candidates) {
        public static final Completion NONE = new Completion(0, List.of());

        public Completion {
            candidates = List.copyOf(candidates);
        }
    }

    /**
     * One suggestion.
     *
     * @param value the text that replaces what was typed from the start of the completion
     * @param description what it is, shown beside it, or {@code null}
     */
    record Candidate(String value, String description) {}
}
