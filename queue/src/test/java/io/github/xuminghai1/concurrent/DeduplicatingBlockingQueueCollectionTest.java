package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Collection contracts where element equality differs from admission keys. */
final class DeduplicatingBlockingQueueCollectionTest {
    private static final long TIMEOUT_SECONDS = 5L;

    private record Element(int key, String value) {
        @Override public boolean equals(Object other) {
            return other instanceof Element element && value.equals(element.value);
        }
        @Override public int hashCode() { return value.hashCode(); }
    }

    private enum BulkRemoval { REMOVE_ALL, RETAIN_ALL, REMOVE_IF }
    private enum AdmissionFailure { DUPLICATE, FULL, NULL_ELEMENT, KEY_EXTRACTION }

    @Test
    void bulkMembershipUsesElementEqualityInsteadOfAdmissionKeys() {
        for (boolean retain : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Element>(3, Element::key);
            Element first = new Element(1, "equal value");
            Element second = new Element(2, "equal value");
            Element tail = new Element(3, "tail");
            assertTrue(queue.addAll(List.of(first, second, tail)));

            // A matching admission key alone does not imply Collection membership.
            Element sameKey = new Element(1, "different value");
            assertSame(first, queue.offerOrGet(sameKey));
            assertFalse(queue.contains(sameKey));
            assertFalse(queue.removeAll(List.of(sameKey)));
            assertContents(queue, first, second, tail);

            List<Element> members = List.of(new Element(99, "equal value"));
            if (retain) {
                assertTrue(queue.retainAll(members));
                assertContents(queue, first, second);
                assertSame(first, queue.offerOrGet(sameKey));
                assertSame(second, queue.offerOrGet(new Element(2, "lookup")));
                assertTrue(queue.offer(tail), "removed key must be reusable");
                assertContents(queue, first, second, tail);
                assertTrue(queue.retainAll(List.of(sameKey)));
                assertTrue(queue.isEmpty(), "same key must not retain unequal elements");
            } else {
                assertTrue(queue.removeAll(members));
                assertContents(queue, tail);
                assertSame(tail, queue.offerOrGet(new Element(3, "lookup")));
                assertTrue(queue.addAll(List.of(first, second)));
                assertContents(queue, tail, first, second);
            }
        }
    }

    @Test
    void addAllFailurePreservesOnlyTheSuccessfullyInsertedPrefix() {
        for (AdmissionFailure scenario : AdmissionFailure.values()) {
            var keyFailure = new IllegalArgumentException("expected key failure");
            int capacity = scenario == AdmissionFailure.FULL ? 2 : 3;
            var queue = new DeduplicatingBlockingQueue<Element>(capacity, element -> {
                if (element.key() == -1) {
                    throw keyFailure;
                }
                return element.key();
            });
            Element original = new Element(1, "original");
            Element prefix = new Element(2, "inserted prefix");
            Element suffix = new Element(4, "unvisited suffix");
            Element rejected = switch (scenario) {
                case DUPLICATE -> new Element(1, "duplicate key");
                case FULL -> new Element(3, "full");
                case NULL_ELEMENT -> null;
                case KEY_EXTRACTION -> new Element(-1, "bad key");
            };
            Class<? extends RuntimeException> expectedType = switch (scenario) {
                case DUPLICATE, FULL -> IllegalStateException.class;
                case NULL_ELEMENT -> NullPointerException.class;
                case KEY_EXTRACTION -> IllegalArgumentException.class;
            };
            queue.add(original);
            RuntimeException actual = assertThrows(expectedType,
                    () -> queue.addAll(Arrays.asList(prefix, rejected, suffix)), scenario.name());
            if (scenario == AdmissionFailure.KEY_EXTRACTION) {
                assertSame(keyFailure, actual);
            }
            assertContents(queue, original, prefix);
            assertEquals(capacity - 2, queue.remainingCapacity());
            assertSame(original, queue.offerOrGet(new Element(1, "lookup")));
            assertSame(prefix, queue.offerOrGet(new Element(2, "lookup")));
            assertSame(original, queue.poll());
            assertSame(prefix, queue.poll());
            assertTrue(queue.offer(original), "prefix failure must not prevent reuse");
            assertTrue(queue.offer(suffix), "unvisited suffix must not reserve a key");
            assertContents(queue, original, suffix);
        }
    }

    @Test
    void partialBulkRemovalFailurePreservesFifoAndUnblocksProducer() throws Exception {
        for (BulkRemoval operation : BulkRemoval.values()) {
            var queue = new DeduplicatingBlockingQueue<Element>(2, Element::key);
            Element removed = new Element(1, "removed head");
            Element remaining = new Element(2, "remaining tail");
            Element admitted = new Element(3, "waiting producer");
            queue.addAll(List.of(removed, remaining));
            var result = new FutureTask<Void>(() -> { queue.put(admitted); return null; });
            Thread producer = Thread.ofVirtual().unstarted(result);
            var failure = new IllegalStateException("expected membership failure");
            List<Element> visited = new ArrayList<>();
            producer.start();
            try {
                awaitWaitingProducer(queue, producer);
                assertSame(failure, assertThrows(IllegalStateException.class,
                        () -> removeThenFail(queue, operation, removed, remaining, visited, failure)));
                // No dequeue or further notification: the first removal must be enough.
                result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                assertEquals(2, visited.size());
                assertSame(removed, visited.get(0));
                assertSame(remaining, visited.get(1));
                assertContents(queue, remaining, admitted);
                assertEquals(0, queue.remainingCapacity());
                assertSame(admitted, queue.offerOrGet(new Element(3, "lookup")));
                assertSame(remaining, queue.poll());
                assertTrue(queue.offer(removed), "successful removal must release its key");
                assertSame(admitted, queue.poll());
                assertSame(removed, queue.poll());
                assertTrue(queue.isEmpty());
            } finally {
                producer.interrupt();
                producer.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
                assertFalse(producer.isAlive(), "producer must terminate");
            }
        }
    }

    private static void removeThenFail(DeduplicatingBlockingQueue<Element> queue,
                                       BulkRemoval operation, Element first, Element second,
                                       List<Element> visited,
                                       RuntimeException failure) {
        if (operation == BulkRemoval.REMOVE_IF) {
            queue.removeIf(element -> {
                visited.add(element);
                if (visited.size() == 2) {
                    throw failure;
                }
                return true;
            });
        } else {
            List<Element> members = List.of(operation == BulkRemoval.REMOVE_ALL ? first : second);
            Collection<Element> membership = new AbstractCollection<>() {
                @Override public Iterator<Element> iterator() { return members.iterator(); }
                @Override public int size() { return members.size(); }
                @Override public boolean contains(Object element) {
                    visited.add((Element) element);
                    if (visited.size() == 2) {
                        throw failure;
                    }
                    return members.contains(element);
                }
            };
            if (operation == BulkRemoval.REMOVE_ALL) {
                queue.removeAll(membership);
            } else {
                queue.retainAll(membership);
            }
        }
    }

    private static void awaitWaitingProducer(DeduplicatingBlockingQueue<?> queue,
                                            Thread producer) throws Exception {
        Field lockField = DeduplicatingBlockingQueue.class.getDeclaredField("putLock");
        Field conditionField = DeduplicatingBlockingQueue.class.getDeclaredField("notFull");
        lockField.setAccessible(true);
        conditionField.setAccessible(true);
        ReentrantLock lock = (ReentrantLock) lockField.get(queue);
        Condition condition = (Condition) conditionField.get(queue);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        do {
            lock.lock();
            try {
                if (lock.getWaitQueueLength(condition) == 1) {
                    return;
                }
            } finally {
                lock.unlock();
            }
            assertTrue(producer.isAlive(), "producer exited before waiting for capacity");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        } while (System.nanoTime() < deadline);
        throw new AssertionError("producer did not wait on notFull");
    }

    private static void assertContents(Collection<Element> queue, Element... expected) {
        List<Element> actual = new ArrayList<>(queue);
        assertEquals(expected.length, actual.size());
        for (int i = 0; i < expected.length; i++) {
            assertSame(expected[i], actual.get(i), "FIFO identity at position " + i);
        }
    }
}
