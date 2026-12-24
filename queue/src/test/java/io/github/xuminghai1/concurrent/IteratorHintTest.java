package io.github.xuminghai1.concurrent;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IteratorHintTest {
    @Test void wrappedAlternatingRemovalsKeepSurvivorOrder() {
        var q = new DeduplicatingBlockingQueue<Integer>(7);
        q.addAll(List.of(-2, -1, 0, 1, 2));
        q.remove();
        q.remove();
        q.addAll(List.of(3, 4, 5, 6));
        assertTrue(q.removeIf(i -> i % 2 == 1));
        assertEquals(List.of(0, 2, 4, 6), List.copyOf(q));
        assertFalse(q.offer(4));
    }

    @Test void shiftedRankAndReinsertedSameReferenceDuringPredicate() {
        var q = new DeduplicatingBlockingQueue<Object>(4);
        Object a = new Object(), b = new Object(), c = new Object(), d = new Object();
        q.addAll(List.of(a, b, c, d));
        q.removeIf(x -> {
            if (x == b) {
                assertSame(a, q.remove());
                q.add(a);
            }
            if (x == c) {
                assertSame(c, q.remove());
                q.add(c);
            }
            return x != a;
        });
        assertEquals(List.of(a, c), List.copyOf(q));
    }
}
