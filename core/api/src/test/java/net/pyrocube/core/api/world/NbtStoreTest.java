package net.pyrocube.core.api.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import org.junit.jupiter.api.Test;

/** The asynchronous twins every store gets from the interface. */
class NbtStoreTest {
    private static final class Memory implements NbtStore<String> {
        final Map<String, CompoundBinaryTag> values = new ConcurrentHashMap<>();
        volatile Thread lastThread;

        public CompoundBinaryTag load(String key) throws IOException {
            lastThread = Thread.currentThread();
            if (key.equals("broken")) throw new IOException("disk on fire");
            return values.get(key);
        }

        public void save(String key, CompoundBinaryTag data) {
            values.put(key, data);
        }

        public CompoundBinaryTag update(String key, UnaryOperator<CompoundBinaryTag> change) {
            return values.compute(
                    key, (k, old) -> change.apply(old == null ? CompoundBinaryTag.empty() : old));
        }

        public boolean delete(String key) {
            return values.remove(key) != null;
        }

        public boolean exists(String key) {
            return values.containsKey(key);
        }

        public List<String> keys() {
            return new ArrayList<>(values.keySet());
        }
    }

    @Test
    void theTwinsDoTheSameAsTheBlockingMethods() {
        Memory store = new Memory();
        store.saveAsync("a", CompoundBinaryTag.builder().putInt("n", 1).build()).join();
        assertEquals(1, store.loadAsync("a").join().getInt("n"));
        assertEquals(2, store.updateAsync("a", t -> t.putInt("n", t.getInt("n") + 1)).join().getInt("n"));
        assertTrue(store.deleteAsync("a").join());
        assertEquals(null, store.loadAsync("a").join());
    }

    @Test
    void theyRunOnAnotherThread() {
        Memory store = new Memory();
        store.loadAsync("a").join();
        assertTrue(store.lastThread.isVirtual());
        assertNotEquals(Thread.currentThread(), store.lastThread);
    }

    @Test
    void aFailureCompletesTheFutureExceptionally() {
        CompletionException failure =
                assertThrows(CompletionException.class, () -> new Memory().loadAsync("broken").join());
        assertInstanceOf(IOException.class, failure.getCause());
        assertEquals("disk on fire", failure.getCause().getMessage());
    }
}
