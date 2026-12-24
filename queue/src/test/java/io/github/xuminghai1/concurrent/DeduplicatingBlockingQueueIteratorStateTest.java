package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.*;

/** Public Iterator state transitions, independent of the queue's internal tickets. */
final class DeduplicatingBlockingQueueIteratorStateTest {
    private record Element(int key) { }

    @Test
    void onlySuccessfulNextGrantsOneRemovalEvenAfterExhaustion() {
        for (int capacity : new int[]{1, 3}) {
            var queue = new DeduplicatingBlockingQueue<Element>(capacity);
            var empty = queue.iterator();
            assertThrows(IllegalStateException.class, empty::remove);
            assertThrows(NoSuchElementException.class, empty::next);
            assertThrows(IllegalStateException.class, empty::remove);

            Element[] elements = new Element[capacity];
            for (int i = 0; i < capacity; i++) {
                elements[i] = new Element(i);
                assertTrue(queue.offer(elements[i]));
            }
            var iterator = queue.iterator();
            assertThrows(IllegalStateException.class, iterator::remove);
            for (int i = 0; i < capacity; i++) {
                assertTrue(iterator.hasNext());
                assertSame(elements[i], iterator.next());
                if (i == capacity - 1) {
                    assertFalse(iterator.hasNext());
                    assertThrows(NoSuchElementException.class, iterator::next);
                }
                iterator.remove();
                assertEquals(capacity - i - 1, queue.size());
                assertEquals(i + 1, queue.remainingCapacity());
                assertThrows(IllegalStateException.class, iterator::remove);
                assertSame(i + 1 < capacity ? elements[i + 1] : null, queue.peek());
            }
            // New queue contents cannot revive an exhausted iterator or its remove grant.
            assertTrue(queue.offer(elements[0]));
            assertSame(elements[0], queue.offerOrGet(new Element(0)));
            assertThrows(NoSuchElementException.class, iterator::next);
            assertThrows(IllegalStateException.class, iterator::remove);
            assertSame(elements[0], queue.poll());
            assertNull(queue.poll());
            assertEquals(capacity, queue.remainingCapacity());
        }
    }
}
