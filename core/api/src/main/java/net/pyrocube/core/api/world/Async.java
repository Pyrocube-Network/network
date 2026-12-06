package net.pyrocube.core.api.world;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/** Runs blocking I/O on its own virtual thread. */
final class Async {
    private Async() {}

    interface Task<T> {
        T run() throws IOException;
    }

    static <T> CompletableFuture<T> run(Task<T> task) {
        final CompletableFuture<T> future = new CompletableFuture<>();
        Thread.startVirtualThread(() -> {
            try {
                future.complete(task.run());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return future;
    }
}
