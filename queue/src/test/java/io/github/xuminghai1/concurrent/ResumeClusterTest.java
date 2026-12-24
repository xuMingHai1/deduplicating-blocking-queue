package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResumeClusterTest {
    record Key(int id, int hash) {
        @Override public int hashCode() { return hash; }
    }

    @Test void mixedHomesRetainCanonicalKeysAfterRemoval() {
        for (int p = 3; p <= 48; p++) {
            var queue = new DeduplicatingBlockingQueue<Key>(64);
            Key[] keys = new Key[64];
            for (int i = 0; i < keys.length; i++)
                queue.add(keys[i] = new Key(i, i < 48 ? 1 : i));
            for (int i = 0; i < p; i++) assertSame(keys[i], queue.remove());
            assertTrue(queue.remove(keys[p]));
            for (int i = p + 1; i < keys.length; i++) {
                assertFalse(queue.offer(new Key(i, keys[i].hash())));
                assertSame(keys[i], queue.remove());
            }
        }
    }
}
