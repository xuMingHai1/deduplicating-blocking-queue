package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IteratorRankRecoveryTest {
    @Test void staleIteratorCannotRemoveSameTailReinsertedAtSameRank() {
        var queue = new DeduplicatingBlockingQueue<Object>(2);
        Object head = new Object(), tail = new Object();
        queue.add(head);
        queue.add(tail);
        var stale = queue.iterator();
        assertSame(head, stale.next());
        assertSame(tail, stale.next());

        // Both the predicted slot and the reference still match, only the ticket changes.
        assertTrue(queue.remove(tail));
        queue.add(tail);
        stale.remove();

        assertEquals(0, queue.remainingCapacity());
        assertSame(tail, queue.offerOrGet(tail));
        assertSame(head, queue.remove());
        assertSame(tail, queue.remove());
    }

    @Test void repeatedRankChangesKeepNewInsertionsInWrappedRing() {
        var queue = new DeduplicatingBlockingQueue<Object>(8);
        Object[] items = new Object[8];
        for (int i = 0; i < 3; i++) {
            queue.add(new Object());
            queue.remove();
        }
        for (int i = 0; i < items.length; i++) {
            items[i] = new Object();
            queue.add(items[i]);
        }
        var iterator = queue.iterator();
        queue.add(queue.remove());
        for (int i = 0; i < items.length; i++) {
            assertSame(items[i], iterator.next());
            if (i == 4) {
                assertSame(items[1], queue.remove());
                assertTrue(queue.remove(items[5]));
                queue.add(items[5]);
            }
            if (i != 1) {
                iterator.remove();
                assertThrows(IllegalStateException.class, iterator::remove);
            }
        }
        assertArrayEquals(new Object[]{items[0], items[5]}, queue.toArray());
    }
}
