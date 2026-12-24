package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingBlockingQueueHeadRemovalTest {
    private record Element(int key) {
        @Override public int hashCode() { return 1; }
    }

    @Test
    void wrappedHeadRemovalPreservesCollisionsAndInsertionTickets() {
        for (int capacity : new int[]{1, 3, 7}) {
            var queue = new DeduplicatingBlockingQueue<Element>(capacity);
            var values = new Element[capacity];
            for (int i = 0; i < capacity; i++) {
                values[i] = new Element(i);
                assertTrue(queue.offer(values[i]));
            }
            for (int round = 0; round < capacity * 4; round++) {
                Element head = values[round % capacity];
                var stale = queue.iterator();
                assertSame(head, stale.next());
                var survivors = queue.iterator();
                assertSame(head, survivors.next());
                assertTrue(queue.remove(new Element(head.key())));
                assertEquals(1, queue.remainingCapacity());
                assertTrue(queue.offer(head));
                stale.remove();
                assertEquals(capacity, queue.size(), "old ticket must not remove reentry");
                for (int offset = 1; offset < capacity; offset++) {
                    Element expected = values[(round + offset) % capacity];
                    assertSame(expected, survivors.next());
                    assertSame(expected, queue.offerOrGet(new Element(expected.key())));
                }
                assertSame(values[(round + 1) % capacity], queue.peek());
            }
            var snapshot = queue.iterator();
            while (snapshot.hasNext()) {
                assertSame(queue.peek(), snapshot.next());
                snapshot.remove();
            }
            assertEquals(0, queue.size());
            assertEquals(capacity, queue.remainingCapacity());
            queue.trimRetired();
            assertTrue(queue.offer(values[0]));
            assertSame(values[0], queue.poll());
        }
    }
}
