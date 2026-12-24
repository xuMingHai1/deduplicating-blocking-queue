package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

/** Retained index entries must not participate in queued-only equality. */
final class DeduplicatingBlockingQueueRetiredEqualityTest {
    private static final class Key {
        final int id;
        final Key forbidden;
        final RuntimeException failure;
        int comparisons;

        Key(int id, Key forbidden, RuntimeException failure) {
            this.id = id;
            this.forbidden = forbidden;
            this.failure = failure;
        }

        @Override public int hashCode() { return 0; }
        @Override public boolean equals(Object other) {
            comparisons++;
            if (other == forbidden) throw failure;
            return other instanceof Key key && id == key.id;
        }
    }

    @Test
    void lookupSkipsRetainedRetiredKeyButComparesLiveCollision() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Key>(8);
        Key retired = new Key(1, null, null);
        Key live = new Key(2, null, null);
        queue.add(retired);
        queue.add(live);
        assertSame(retired, queue.poll());
        // Nonfull -> nonempty dequeue leaves one retired entry below the batch
        // threshold. Verify that setup explicitly so eager reclaim cannot hide it.
        Field field = DeduplicatingBlockingQueue.class.getDeclaredField("keys");
        field.setAccessible(true);
        Object[] keys = (Object[]) field.get(queue);
        assertSame(retired, keys[0]);

        var failure = new IllegalStateException("forbidden equality argument");
        Key replacement = new Key(1, retired, failure);
        assertSame(replacement, queue.offerOrGet(replacement));
        assertEquals(1, replacement.comparisons, "only live collision is compared");
        assertSame(retired, keys[0], "fixture must retain the retired key during lookup");
        Key duplicate = new Key(2, retired, failure);
        assertSame(live, queue.offerOrGet(duplicate));
        assertEquals(1, duplicate.comparisons);

        Key rejected = new Key(3, live, failure);
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> queue.offerOrGet(rejected)));
        assertEquals(1, rejected.comparisons, "retired key must also be skipped on failure path");
        assertEquals(2, queue.size());
        assertEquals(6, queue.remainingCapacity());
        assertSame(live, queue.poll());
        assertSame(replacement, queue.poll());
        assertNull(queue.poll());
        assertSame(retired, queue.offerOrGet(retired));
        assertSame(retired, queue.poll());
        assertEquals(8, queue.remainingCapacity());
    }
}
