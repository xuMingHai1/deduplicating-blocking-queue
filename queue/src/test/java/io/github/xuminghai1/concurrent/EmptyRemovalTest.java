package io.github.xuminghai1.concurrent;

import java.util.AbstractCollection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EmptyRemovalTest {
    @Test
    void emptyArgumentsPreserveWrappedQueueAndTicket() {
        var q = new DeduplicatingBlockingQueue<Integer>(2);
        q.add(1);
        q.add(2);
        q.remove();
        q.add(3);
        var it = q.iterator();
        it.next();
        for (var empty : List.of(List.of(), Set.of(), Collections.emptyList(), Collections.emptySet())) {
            assertFalse(q.removeAll(empty));
            assertArrayEquals(new Object[]{2, 3}, q.toArray());
        }
        it.remove();
        assertEquals(3, q.remove());
        assertThrows(NullPointerException.class, () -> q.removeAll(null));
    }

    @Test
    void customEmptyMembershipStillRunsAndCanThrow() {
        var q = new DeduplicatingBlockingQueue<Integer>(1);
        q.add(1);
        var empty = new AbstractCollection<Integer>() {
            public int size() { return 0; }
            public Iterator<Integer> iterator() { return Collections.emptyIterator(); }
            public boolean contains(Object o) { throw new IllegalStateException(); }
        };
        assertThrows(IllegalStateException.class, () -> q.removeAll(empty));
        assertEquals(1, q.remove());
    }
}
