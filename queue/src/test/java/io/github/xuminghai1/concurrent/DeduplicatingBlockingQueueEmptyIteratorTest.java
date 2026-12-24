package io.github.xuminghai1.concurrent;

import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DeduplicatingBlockingQueueEmptyIteratorTest {
    @Test
    void emptySnapshotStaysEmptyAfterRetiredSlotReuse() {
        var queue = new DeduplicatingBlockingQueue<Object>(1);
        Object item = new Object();
        queue.add(item);
        var old = queue.iterator();
        assertSame(item, old.next());
        assertSame(item, queue.poll());
        var empty = queue.iterator();
        queue.add(item);
        assertFalse(empty.hasNext());
        assertThrows(NoSuchElementException.class, empty::next);
        assertThrows(IllegalStateException.class, empty::remove);
        assertThrows(NullPointerException.class, () -> empty.forEachRemaining(null));
        empty.forEachRemaining(value -> fail("unexpected element"));
        old.remove();
        assertSame(item, queue.poll());
    }
}
