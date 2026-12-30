package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Spliterator;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingBlockingQueueSpliteratorTest {
    private record Element(int key, String value) {
        @Override public boolean equals(Object other) {
            return other instanceof Element e && value.equals(e.value);
        }
        @Override public int hashCode() { return value.hashCode(); }
    }

    @Test
    void consumedSlotsAndSpentSplitsReleaseReferences() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Object>(4);
        Object a = new Object(), b = new Object(), c = new Object(), d = new Object();
        queue.addAll(List.of(a, b, c, d));
        var suffix = queue.spliterator();
        var prefix = suffix.trySplit();
        assertNotNull(prefix);
        queue.clear();
        var array = suffix.getClass().getDeclaredField("array");
        array.setAccessible(true);
        Object[] snapshot = (Object[]) array.get(suffix);
        assertThrows(NullPointerException.class, () -> prefix.tryAdvance(null));
        assertTrue(prefix.tryAdvance(item -> assertSame(a, item)));
        assertNull(snapshot[0]);
        assertSame(b, snapshot[1]);
        var failure = new IllegalStateException();
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> prefix.tryAdvance(item -> { throw failure; })));
        assertNull(array.get(prefix));
        assertNull(snapshot[1]);
        assertThrows(NullPointerException.class, () -> suffix.forEachRemaining(null));
        assertEquals(List.of(c, d), StreamSupport.stream(suffix, false).toList());
        assertNull(array.get(suffix));
        assertArrayEquals(new Object[4], snapshot);
    }

    @Test
    void failingBulkTraversalReleasesOnlyItsOwnRange() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Integer>(4);
        queue.addAll(List.of(1, 2, 3, 4));
        var suffix = queue.spliterator();
        var prefix = suffix.trySplit();
        assertNotNull(prefix);
        var array = suffix.getClass().getDeclaredField("array");
        array.setAccessible(true);
        Object[] snapshot = (Object[]) array.get(suffix);
        var failure = new IllegalArgumentException();
        assertSame(failure, assertThrows(IllegalArgumentException.class,
                () -> suffix.forEachRemaining(item -> {
                    assertEquals(3, item);
                    throw failure;
                })));
        assertEquals(0, suffix.estimateSize());
        assertArrayEquals(new Object[]{1, 2, null, null}, snapshot);
        assertNull(array.get(suffix));
        assertEquals(List.of(1, 2), StreamSupport.stream(prefix, false).toList());
    }

    @Test
    void capturedTraversalPreservesFifoIdentityAcrossQueueChanges() {
        var queue = new DeduplicatingBlockingQueue<Element>(3, Element::key);
        var first = new Element(1, "equal");
        var second = new Element(2, "equal");
        queue.addAll(List.of(first, second));
        var traversal = queue.spliterator();
        assertTrue(traversal.hasCharacteristics(Spliterator.ORDERED | Spliterator.NONNULL));
        assertFalse(traversal.hasCharacteristics(Spliterator.DISTINCT));
        queue.clear();
        queue.add(new Element(3, "later"));
        Object[] captured = StreamSupport.stream(traversal, true).toArray();
        assertEquals(2, captured.length);
        assertSame(first, captured[0]);
        assertSame(second, captured[1]);
        queue.clear();
        queue.addAll(List.of(first, second));
        assertEquals(1, queue.parallelStream().distinct().count(),
                "key uniqueness must not suppress element-equality distinct processing");
    }

    @Test
    void splitSizesTrackCapturedRemainderIncludingWrappedAndEmptyQueues() {
        for (int length = 0; length <= 7; length++) {
            var queue = new DeduplicatingBlockingQueue<Element>(7, Element::key);
            for (int i = 0; i < 5; i++) queue.add(new Element(100 + i, "prefix"));
            for (int i = 0; i < 5; i++) queue.poll();
            var expected = new ArrayList<Element>();
            for (int i = 0; i < length; i++) {
                var element = new Element(i, "equal");
                expected.add(element);
                queue.add(element);
            }
            var traversal = queue.spliterator();
            queue.clear();
            queue.add(new Element(99, "later"));
            assertEquals(length, traversal.getExactSizeIfKnown());
            var actual = new ArrayList<Element>();
            if (length > 0) {
                assertTrue(traversal.tryAdvance(actual::add));
                assertEquals(length - 1, traversal.getExactSizeIfKnown());
            }
            collectSplits(traversal, actual);
            assertEquals(expected.size(), actual.size());
            for (int i = 0; i < length; i++) assertSame(expected.get(i), actual.get(i));
        }
    }

    private static void collectSplits(Spliterator<Element> traversal, List<Element> values) {
        assertTrue(traversal.hasCharacteristics(Spliterator.SIZED | Spliterator.SUBSIZED
                | Spliterator.ORDERED | Spliterator.NONNULL));
        assertFalse(traversal.hasCharacteristics(Spliterator.DISTINCT));
        long before = traversal.getExactSizeIfKnown();
        var prefix = traversal.trySplit();
        if (prefix != null) {
            assertEquals(before, prefix.getExactSizeIfKnown() + traversal.getExactSizeIfKnown());
            collectSplits(prefix, values);
            collectSplits(traversal, values);
        } else {
            int start = values.size();
            traversal.forEachRemaining(values::add);
            assertEquals(before, values.size() - start);
        }
        assertEquals(0, traversal.getExactSizeIfKnown());
    }

    @Test
    void concurrentSizeChangesDoNotCorruptStreamArrayAllocation() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Integer>(32);
        var stop = new AtomicBoolean();
        var writerResult = new FutureTask<Void>(() -> {
            while (!stop.get()) {
                for (int i = 0; i < 32; i++) queue.offer(i);
                queue.clear();
            }
            return null;
        });
        Thread writer = Thread.ofPlatform().daemon().unstarted(writerResult);
        writer.start();
        try {
            for (int trial = 0; trial < 10_000; trial++) {
                Object[] values = queue.stream().toArray();
                assertTrue(values.length <= 32);
                int previous = -1;
                for (Object value : values) {
                    int current = (Integer) value;
                    assertTrue(current > previous, "snapshot must preserve producer FIFO");
                    previous = current;
                }
            }
        } finally {
            stop.set(true);
            writerResult.get(5, TimeUnit.SECONDS);
            writer.join(5000);
            assertFalse(writer.isAlive());
        }
    }
}
