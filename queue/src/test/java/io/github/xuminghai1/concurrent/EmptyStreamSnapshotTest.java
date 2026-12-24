package io.github.xuminghai1.concurrent;

import java.util.Spliterator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EmptyStreamSnapshotTest {
    @Test
    void emptyTraversalsStayEmptyAcrossRefill() {
        var queue = new DeduplicatingBlockingQueue<String>(1);
        queue.add("old");
        queue.remove();
        assertNotSame(queue.toArray(), queue.toArray());
        var first = queue.stream();
        var limited = queue.parallelStream().limit(1);
        var split = queue.spliterator();
        queue.add("new");
        assertTrue(split.hasCharacteristics(Spliterator.ORDERED | Spliterator.NONNULL
                | Spliterator.SIZED | Spliterator.SUBSIZED));
        assertEquals(0, split.getExactSizeIfKnown());
        assertNull(split.trySplit());
        assertFalse(split.tryAdvance(value -> fail()));
        assertTrue(first.findFirst().isEmpty());
        assertEquals(0, limited.toArray().length);
        assertSame(queue.peek(), queue.stream().findFirst().orElseThrow());
    }
}
