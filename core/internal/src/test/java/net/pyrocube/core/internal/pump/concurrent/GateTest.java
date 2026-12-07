package net.pyrocube.core.internal.pump.concurrent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.pyrocube.core.internal.pump.PumpException;
import org.junit.jupiter.api.Test;

class GateTest {
    @Test
    void closeWithNothingRunningReturnsAtOnce() {
        final Gate gate = new Gate("thing");
        assertFalse(gate.isClosed());
        assertTrue(gate.close(Duration.ofSeconds(5)));
        assertTrue(gate.isClosed());
    }

    @Test
    void enterAfterCloseIsRejected() {
        final Gate gate = new Gate("thing");
        gate.close(Duration.ZERO);
        final PumpException e = assertThrows(PumpException.class, gate::enter);
        assertTrue(e.getMessage().contains("thing is closed"), e.getMessage());
    }

    @Test
    void closeWaitsForRunningOperationsButRejectsNewOnes() throws Exception {
        final Gate gate = new Gate("thing");
        final CountDownLatch inside = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CompletableFuture<Void> operation =
                Async.run(
                        () -> {
                            gate.enter();
                            try {
                                inside.countDown();
                                release.await();
                            } catch (InterruptedException e) {
                                throw new AssertionError(e);
                            } finally {
                                gate.exit();
                            }
                        });
        assertTrue(inside.await(5, TimeUnit.SECONDS));

        final CompletableFuture<Boolean> closed =
                Async.supply(() -> gate.close(Duration.ofSeconds(10)));
        while (!gate.isClosed()) Thread.onSpinWait();
        // closing has started, the running operation still holds the gate
        assertFalse(closed.isDone());
        assertThrows(PumpException.class, gate::enter);

        release.countDown();
        assertTrue(closed.get(5, TimeUnit.SECONDS), "close saw every operation finish");
        operation.get(5, TimeUnit.SECONDS);
    }

    @Test
    void closeGivesUpAfterTheTimeout() throws Exception {
        final Gate gate = new Gate("thing");
        gate.enter(); // never exited
        assertFalse(gate.close(Duration.ofMillis(50)));
        assertTrue(gate.isClosed());
        assertThrows(PumpException.class, gate::enter);
    }

    @Test
    void manyThreadsEnteringWhileClosingEitherFinishOrAreRejected() throws Exception {
        final Gate gate = new Gate("thing");
        final AtomicInteger finished = new AtomicInteger();
        final AtomicInteger rejected = new AtomicInteger();
        final AtomicInteger running = new AtomicInteger();
        final CompletableFuture<?>[] workers = new CompletableFuture<?>[200];
        for (int i = 0; i < workers.length; i++) {
            workers[i] =
                    Async.run(
                            () -> {
                                for (int n = 0; n < 200; n++) {
                                    try {
                                        gate.enter();
                                    } catch (PumpException e) {
                                        rejected.incrementAndGet();
                                        return;
                                    }
                                    try {
                                        running.incrementAndGet();
                                        Thread.onSpinWait();
                                        running.decrementAndGet();
                                        finished.incrementAndGet();
                                    } finally {
                                        gate.exit();
                                    }
                                }
                            });
        }
        Thread.sleep(2);
        assertTrue(gate.close(Duration.ofSeconds(10)));
        // close returned: nothing may be inside any more
        assertEquals(0, running.get());
        CompletableFuture.allOf(workers).get(10, TimeUnit.SECONDS);
        assertTrue(finished.get() > 0);
    }
}
