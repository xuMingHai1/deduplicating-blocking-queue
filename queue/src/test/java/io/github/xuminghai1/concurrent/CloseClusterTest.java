package io.github.xuminghai1.concurrent;

import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CloseClusterTest {
    record Key(int id) {
        @Override public int hashCode() { return 1; }
    }

    @Test void closingTwicePreservesLiveTicketsAndDrainOrder() {
        var queue = new DeduplicatingBlockingQueue<Key>(16);
        for (int i = 0; i < 16; i++) queue.add(new Key(i));
        var iterator = queue.iterator();
        for (int i = 0; i < 6; i++) assertSame(iterator.next(), queue.remove());
        assertSame(queue.peek(), iterator.next());
        queue.closeForInsertions();
        assertThrows(RejectedExecutionException.class, () -> queue.offer(new Key(7)));
        iterator.remove();
        assertEquals(new Key(7), queue.remove());
        assertEquals(new Key(8), queue.remove());
        queue.closeForInsertions();
        for (int i = 9; i < 16; i++) assertEquals(new Key(i), queue.remove());
        assertTrue(queue.isEmpty());
    }
}
