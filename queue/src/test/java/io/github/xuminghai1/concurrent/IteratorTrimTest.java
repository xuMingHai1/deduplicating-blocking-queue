package io.github.xuminghai1.concurrent;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IteratorTrimTest {
    private record Item(int id) {
        @Override public int hashCode() { return 1; }
    }

    @Test void headAfterPartialDrainPreservesTicketsAndReinsertion() {
        var q = new DeduplicatingBlockingQueue<Item>(8);
        for (int i = 0; i < 8; i++) {
            q.add(new Item(i));
        }
        for (int i = 0; i < 4; i++) {
            q.remove();
        }
        var stale = q.iterator();
        var head = stale.next();
        var current = q.iterator();
        assertSame(head, current.next());
        current.remove();
        assertTrue(q.offer(head));
        stale.remove();
        assertFalse(q.offer(new Item(5)));
        current.next();
        current.remove();
        assertEquals(List.of(new Item(6), new Item(7), head), List.copyOf(q));
        assertSame(head, q.toArray()[2]);
    }
}
