package net.pyrocube.core.internal.pump.concurrent;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import net.pyrocube.core.internal.pump.PumpException;

/**
 * Admission control of a closeable resource: operations {@linkplain #enter() enter} and {@linkplain
 * #exit() exit}, {@link #close} stops new ones and waits for the running ones.
 *
 * <p>It exists so that {@code close()} is safe to call while other threads are still reading or
 * writing: those operations finish normally and only operations that start afterwards are rejected.
 * A {@link java.util.concurrent.locks.ReadWriteLock} cannot do this for code that fans work out to
 * other threads: a queued writer blocks the children of an operation that already holds the read
 * lock, and the operation waits for the children. The gate never blocks an operation, it only
 * counts them.
 *
 * <p>Operations that fan out admit once at the top and use internal, ungated variants for their
 * children, so closing never fails half of a bulk call.
 *
 * <p>Thread-safe, lock free on the hot path (one atomic add per enter and exit).
 */
public final class Gate {
    private final String what;
    private final Semaphore permits = new Semaphore(Integer.MAX_VALUE);
    private volatile boolean closing;

    /**
     * @param what the resource name used in the "is closed" message
     */
    public Gate(String what) {
        this.what = what;
    }

    /**
     * Admits an operation, every call must be paired with {@link #exit()}.
     *
     * @throws PumpException if the resource is closing or closed
     */
    public void enter() throws PumpException {
        if (closing || !permits.tryAcquire()) throw new PumpException(what + " is closed");
    }

    public void exit() {
        permits.release();
    }

    /** Whether {@link #close} has been called. */
    public boolean isClosed() {
        return closing;
    }

    /**
     * Rejects new operations and waits for the running ones to {@linkplain #exit() exit}.
     *
     * @return {@code true} if every operation finished within {@code timeout}, {@code false} if
     *     some were still running (the gate stays closed either way)
     */
    public boolean close(Duration timeout) {
        closing = true;
        try {
            // Taking every permit succeeds exactly when no operation holds one.
            return permits.tryAcquire(Integer.MAX_VALUE, timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
