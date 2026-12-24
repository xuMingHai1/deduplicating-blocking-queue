package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class QueueStringTest {
    @Test
    void singletonFormatsOnceEvenWhenCallbackClearsQueue() {
        var queue = new DeduplicatingBlockingQueue<Object>(1);
        queue.add(queue);
        assertEquals("[(this Collection)]", queue.toString());
        queue.clear();
        queue.add(new Object() {
            @Override public String toString() {
                assertSame(this, queue.remove());
                return null;
            }
        });
        assertEquals("[null]", queue.toString());
        assertTrue(queue.isEmpty());
    }

    @Test
    void formatsWrappedSnapshotWithSelfAndNullText() {
        var queue = new DeduplicatingBlockingQueue<Object>(3);
        assertEquals("[]", queue.toString());
        queue.add("discard");
        queue.add("first");
        queue.remove();
        queue.add(queue);
        queue.add(new Object() {
            @Override public String toString() { return null; }
        });
        assertEquals("[first, (this Collection), null]", queue.toString());
    }

    @Test
    void callbacksCanMutateQueueAndPropagateFailures() {
        var queue = new DeduplicatingBlockingQueue<Object>(2);
        queue.add(new Object() {
            @Override public String toString() {
                queue.clear();
                queue.add("replacement");
                return "first";
            }
        });
        queue.add("second");
        assertEquals("[first, second]", queue.toString());
        assertEquals("[replacement]", queue.toString());
        var failure = new IllegalStateException();
        queue.add(new Object() {
            @Override public String toString() { throw failure; }
        });
        assertSame(failure, assertThrows(IllegalStateException.class, queue::toString));
        assertEquals(2, queue.size());
    }

    @Test
    void rendersLongMixedTextOncePerEntry() {
        var queue = new DeduplicatingBlockingQueue<Object>(2);
        var text = "汉字".repeat(4096);
        queue.add("latin");
        queue.add(new Object() {
            boolean called;
            @Override public String toString() {
                assertFalse(called);
                called = true;
                return text;
            }
        });
        assertEquals("[latin, " + text + "]", queue.toString());
    }
}
