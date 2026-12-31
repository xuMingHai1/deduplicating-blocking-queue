package io.github.xuminghai1.concurrent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Observable target-side effects, also checked against the bare JDK queue. */
final class DeduplicatingBlockingQueueDrainTargetTest {
    private record Element(int key, String value) {
        @Override public boolean equals(Object other) {
            return other instanceof Element element && value.equals(element.value);
        }
        @Override public int hashCode() { return value.hashCode(); }
    }

    private enum QueueKind {
        DEDUPLICATING, LINKED_HASH_MAP, CONCURRENT_HASH_MAP, LINKED_BLOCKING;

        BlockingQueue<Element> create() {
            return switch (this) {
                case DEDUPLICATING -> new DeduplicatingBlockingQueue<>(4, Element::key);
                case LINKED_HASH_MAP -> new LinkedHashMapDeduplicatingBlockingQueue<>(4, Element::key);
                case CONCURRENT_HASH_MAP -> new ConcurrentHashMapDeduplicatingBlockingQueue<>(4, Element::key);
                case LINKED_BLOCKING -> new LinkedBlockingQueue<>(4);
            };
        }
    }

    @ParameterizedTest
    @EnumSource(QueueKind.class)
    void arrayListSubclassReceivesOnlyAddCallsAndCanRejectTheSuffix(QueueKind kind) {
        BlockingQueue<Element> queue = kind.create();
        Element first = new Element(1, "first");
        Element second = new Element(2, "second");
        queue.addAll(List.of(first, second));
        var target = new ArrayList<Element>() {
            @Override public void ensureCapacity(int capacity) {
                throw new AssertionError("unexpected capacity callback");
            }
            @Override public boolean add(Element element) {
                if (element == second) throw new IllegalArgumentException();
                return super.add(element);
            }
        };

        assertThrows(IllegalArgumentException.class, () -> queue.drainTo(target));
        assertEquals(1, target.size());
        assertSame(first, target.getFirst());
        assertEquals(1, queue.size());
        assertSame(second, queue.peek());
    }

    @ParameterizedTest
    @EnumSource(QueueKind.class)
    void targetSetMayKeepItsRepresentativeWhileSourceRemovesAllDrainedKeys(QueueKind kind) {
        BlockingQueue<Element> queue = kind.create();
        Element first = new Element(1, "equal value");
        Element second = new Element(2, "equal value");
        Element third = new Element(3, "new target value");
        Element tail = new Element(4, "outside drain limit");
        queue.addAll(List.of(first, second, third, tail));
        Element existing = new Element(99, "equal value");
        var target = new LinkedHashSet<Element>();
        target.add(existing);

        // The first two adds return false. The source must still remove them,
        // continue to the third item, and count all three normal add returns.
        assertEquals(3, queue.drainTo(target, 3));
        assertIdentities(target, existing, third);
        assertIdentities(queue, tail);
        assertEquals(3, queue.remainingCapacity());

        // Even keys whose objects were not stored by the Set are now reusable.
        assertTrue(queue.addAll(List.of(first, second, third)));
        assertIdentities(queue, tail, first, second, third);
        for (Element expected : List.of(tail, first, second, third)) {
            assertSame(expected, queue.poll());
        }
        assertTrue(queue.isEmpty());
        assertEquals(4, queue.remainingCapacity());
    }

    @ParameterizedTest
    @EnumSource(QueueKind.class)
    void targetWriteThenThrowLeavesFailingItemInBothCollections(QueueKind kind) {
        for (int failurePosition : new int[]{1, 2}) {
            BlockingQueue<Element> queue = kind.create();
            Element first = new Element(1, "first");
            Element second = new Element(2, "second");
            Element tail = new Element(3, "unvisited tail");
            queue.addAll(List.of(first, second, tail));
            var stored = new ArrayList<Element>();
            var failure = new IllegalStateException("target failed after storing item");
            var target = new AbstractCollection<Element>() {
                @Override public Iterator<Element> iterator() { return stored.iterator(); }
                @Override public int size() { return stored.size(); }
                @Override public boolean add(Element element) {
                    stored.add(element);
                    if (stored.size() == failurePosition) {
                        throw failure;
                    }
                    return true;
                }
            };

            assertSame(failure, assertThrows(IllegalStateException.class,
                    () -> queue.drainTo(target)));
            if (failurePosition == 1) {
                assertIdentities(target, first);
                assertIdentities(queue, first, second, tail);
            } else {
                assertIdentities(target, first, second);
                assertIdentities(queue, second, tail);
            }
            assertEquals(failurePosition, queue.remainingCapacity());
            assertSame(stored.getLast(), queue.peek(),
                    "the failing item must retain the same identity on both sides");
            if (queue instanceof DeduplicatingBlockingQueue<Element> deduplicating) {
                Element retained = stored.getLast();
                assertSame(retained, deduplicating.offerOrGet(
                        new Element(retained.key(), "lookup by retained key")));
            }
            if (queue instanceof LinkedHashMapDeduplicatingBlockingQueue<Element> reference) {
                Element retained = stored.getLast();
                assertSame(retained, reference.offerOrGet(
                        new Element(retained.key(), "lookup by retained key")));
            }
            if (queue instanceof ConcurrentHashMapDeduplicatingBlockingQueue<Element> concurrent) {
                Element retained = stored.getLast();
                assertSame(retained, concurrent.offerOrGet(
                        new Element(retained.key(), "lookup by retained key")));
            }
            if (failurePosition == 2) {
                assertTrue(queue.offer(first), "only the normally returned prefix releases its key");
                assertIdentities(queue, second, tail, first);
            }
            var remainder = new ArrayList<Element>(queue);
            for (Element expected : remainder) {
                assertSame(expected, queue.poll());
            }
            assertTrue(queue.isEmpty());
            assertEquals(4, queue.remainingCapacity());
            assertTrue(queue.addAll(List.of(first, second, tail)));
            assertIdentities(queue, first, second, tail);
        }
    }

    private static void assertIdentities(Collection<Element> actual, Element... expected) {
        List<Element> snapshot = new ArrayList<>(actual);
        assertEquals(expected.length, snapshot.size());
        for (int i = 0; i < expected.length; i++) {
            assertSame(expected[i], snapshot.get(i), "identity at position " + i);
        }
    }
}
