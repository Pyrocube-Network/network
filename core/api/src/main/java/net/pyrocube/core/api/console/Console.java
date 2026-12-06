package net.pyrocube.core.api.console;

/** A console that reads commands for a server until it is closed. */
public interface Console extends AutoCloseable {
    /** Stops reading and releases the terminal. Does nothing the second time. */
    @Override
    void close();
}
