package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Single-element membership, exception safety, and insertion identity on rebuild. */
final class DeduplicatingBlockingQueueMembershipTest {
    private static final long TIMEOUT_SECONDS = 5L;

    private record Element(int key, String value) {
        @Override public boolean equals(Object other) {
            return other instanceof Element element && value.equals(element.value);
        }
        @Override public int hashCode() { return value.hashCode(); }
    }

    @Test
    void singleRemovalUsesElementEqualityAndRemovesOnlyTheFirstMatch() {
        var queue = new DeduplicatingBlockingQueue<Element>(5, Element::key);
        Element discardedFirst = new Element(10, "discarded first");
        Element discardedSecond = new Element(11, "discarded second");
        Element first = new Element(1, "equal value");
        Element second = new Element(2, "equal value");
        Element tail = new Element(3, "tail");
        Element wrapped = new Element(4, "wrapped");
        queue.addAll(List.of(discardedFirst, discardedSecond, first, second, tail));
        assertSame(discardedFirst, queue.poll());
        assertSame(discardedSecond, queue.poll());
        assertTrue(queue.offer(wrapped));
        // Live entries now cross the ring boundary; a consumed slot can be retired.
        assertFalse(queue.contains(discardedSecond));
        assertFalse(queue.remove(discardedSecond));

        Element sameKey = new Element(1, "different value");
        assertSame(first, queue.offerOrGet(sameKey));
        assertFalse(queue.contains(sameKey));
        assertFalse(queue.remove(sameKey));
        assertContents(queue, first, second, tail, wrapped);

        Element equalProbe = new Element(99, "equal value");
        assertTrue(queue.contains(equalProbe));
        assertTrue(queue.remove(equalProbe));
        assertContents(queue, second, tail, wrapped);
        assertSame(second, queue.offerOrGet(new Element(2, "lookup")));
        assertTrue(queue.offer(sameKey), "removed key must be reusable before another dequeue");
        assertContents(queue, second, tail, wrapped, sameKey);

        assertTrue(queue.remove(equalProbe));
        assertFalse(queue.contains(equalProbe));
        assertFalse(queue.remove(equalProbe));
        assertContents(queue, tail, wrapped, sameKey);
        assertSame(sameKey, queue.offerOrGet(new Element(1, "lookup")));
        assertSame(tail, queue.poll());
        assertSame(wrapped, queue.poll());
        assertSame(sameKey, queue.poll());
        assertTrue(queue.isEmpty());
    }

    @Test
    void throwingEqualityPreservesWorkAndReleasesBothLocks() throws Exception {
        for (boolean remove : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Element>(3, Element::key);
            Element first = new Element(1, "first");
            Element second = new Element(2, "second");
            Element tail = new Element(3, "tail");
            queue.addAll(List.of(first, second, tail));
            var failure = new IllegalArgumentException("expected probe equality failure");
            var comparisons = new AtomicInteger();
            Object probe = new Object() {
                @Override public boolean equals(Object other) {
                    if (this == other) {
                        return true;
                    }
                    if (comparisons.incrementAndGet() == 2) {
                        throw failure;
                    }
                    return false;
                }
                @Override public int hashCode() {
                    throw new AssertionError("membership must not hash the probe");
                }
            };
            assertSame(failure, assertThrows(IllegalArgumentException.class, () -> {
                if (remove) {
                    queue.remove(probe);
                } else {
                    queue.contains(probe);
                }
            }));
            assertEquals(2, comparisons.get());
            assertContents(queue, first, second, tail);

            ReentrantLock putLock = lockOf(queue, "putLock");
            ReentrantLock takeLock = lockOf(queue, "takeLock");
            // A same-thread operation could conceal a leaked reentrant lock.
            // Timed acquisition also makes the regression fail without hanging.
            var recovery = new FutureTask<Void>(() -> {
                assertTrue(putLock.tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS), "producer lock leaked");
                try {
                    assertTrue(takeLock.tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS), "consumer lock leaked");
                    takeLock.unlock();
                } finally {
                    putLock.unlock();
                }
                assertSame(first, queue.poll());
                Element replacement = new Element(1, "replacement");
                assertTrue(queue.offer(replacement));
                assertSame(second, queue.offerOrGet(new Element(2, "lookup")));
                assertSame(tail, queue.offerOrGet(new Element(3, "lookup")));
                assertContents(queue, second, tail, replacement);
                return null;
            });
            Thread worker = Thread.ofVirtual().name("membership-recovery").start(recovery);
            try {
                recovery.get(3 * TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } finally {
                worker.interrupt();
                worker.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
                assertFalse(worker.isAlive(), "recovery worker did not stop");
            }
        }
    }

    @Test
    void middleRemovalPreservesSnapshotTicketsAcrossCompactionAndReinsertion() {
        var queue = new DeduplicatingBlockingQueue<Element>(4, Element::key);
        Element first = new Element(1, "first");
        Element middle = new Element(2, "middle");
        Element captured = new Element(3, "captured");
        Element tail = new Element(4, "tail");
        queue.addAll(List.of(first, middle, captured, tail));
        Iterator<Element> remover = queue.iterator();
        Iterator<Element> oldSnapshot = queue.iterator();
        for (Iterator<Element> iterator : List.of(remover, oldSnapshot)) {
            assertSame(first, iterator.next());
            assertSame(middle, iterator.next());
            assertSame(captured, iterator.next());
        }

        assertTrue(queue.remove(new Element(99, "middle")));
        assertContents(queue, first, captured, tail);
        remover.remove();
        assertContents(queue, first, tail);
        assertTrue(queue.offer(captured));
        oldSnapshot.remove();
        assertContents(queue, first, tail, captured);
        assertSame(captured, queue.offerOrGet(new Element(3, "lookup")));
        assertSame(tail, remover.next(), "snapshot traversal must survive queue compaction");
        assertFalse(remover.hasNext());
    }

    private static ReentrantLock lockOf(DeduplicatingBlockingQueue<?> queue, String name)
            throws ReflectiveOperationException {
        Field field = DeduplicatingBlockingQueue.class.getDeclaredField(name);
        field.setAccessible(true);
        return (ReentrantLock) field.get(queue);
    }

    private static void assertContents(DeduplicatingBlockingQueue<Element> queue, Element... expected) {
        assertEquals(expected.length, queue.size());
        List<Element> actual = Arrays.asList(queue.toArray(Element[]::new));
        assertEquals(expected.length, actual.size());
        for (int i = 0; i < expected.length; i++) {
            assertSame(expected[i], actual.get(i), "FIFO identity at index " + i);
        }
    }
}
