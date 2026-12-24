package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RemoveClusterTest {
    record Key(int id) {
        @Override public int hashCode() { return 1; }
    }

    @Test void removalAfterRetirementPreservesSurvivorTicketsAndIndex() {
        for (int target : new int[]{6, 10, 15, 20}) {
            var queue = new DeduplicatingBlockingQueue<Key>(16);
            for (int i = 0; i < 16; i++) queue.add(new Key(i));
            var iterator = queue.iterator();
            for (int i = 0; i < 6; i++) assertSame(iterator.next(), queue.remove());
            iterator.next();
            Key survivor = iterator.next();
            assertEquals(target < 16, queue.remove(new Key(target)));
            assertFalse(queue.offer(new Key(7)));
            iterator.remove();
            assertTrue(queue.offer(survivor));
            for (int i = 6; i < 16; i++) {
                if (i != target && i != 7) assertEquals(new Key(i), queue.remove());
            }
            assertSame(survivor, queue.remove());
            assertTrue(queue.isEmpty());
        }
    }
}
