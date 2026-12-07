package net.pyrocube.core.internal.pump.concurrent;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/**
 * Runs blocking operations on virtual threads and exposes them as futures.
 *
 * <p>Every call gets its own virtual thread, which suits the blocking positional file I/O of this
 * library and never occupies a platform thread while waiting. The thread is separate from the
 * executor that bulk operations fan their stages out to: an operation waits for its stage tasks, so
 * running it on the same bounded pool could starve it.
 */
public final class Async {
    /** A blocking operation that may fail with an {@link IOException}. */
    @FunctionalInterface
    public interface IoSupplier<T> {
        T get() throws IOException;
    }

    /** A blocking operation without a result. */
    @FunctionalInterface
    public interface IoRunnable {
        void run() throws IOException;
    }

    private Async() {}

    /**
     * Starts {@code op} on a new virtual thread.
     *
     * @return a future completed with the result, or exceptionally with whatever {@code op} threw
     */
    public static <T> CompletableFuture<T> supply(IoSupplier<T> op) {
        final CompletableFuture<T> future = new CompletableFuture<>();
        Thread.ofVirtual()
                .start(() -> {
                    try {
                        future.complete(op.get());
                    } catch (Throwable t) {
                        future.completeExceptionally(t);
                    }
                });
        return future;
    }

    /** Like {@link #supply} for an operation that returns nothing. */
    public static CompletableFuture<Void> run(IoRunnable op) {
        return supply(() -> {
            op.run();
            return null;
        });
    }
}
