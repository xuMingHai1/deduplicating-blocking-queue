package io.github.xuminghai1.concurrent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Bulk callbacks overlap external removal and reinsertion of captured objects. */
final class DeduplicatingBlockingQueueBulkSnapshotTest {
    private static final long BOUND_SECONDS = 5L;

    private record Element(int key, String value) { }
    private enum BulkRemoval { REMOVE_ALL, RETAIN_ALL, REMOVE_IF }

    private static Stream<Arguments> operations() {
        return Arrays.stream(QueueImplementation.values()).flatMap(implementation ->
                Arrays.stream(BulkRemoval.values()).map(operation -> Arguments.of(implementation, operation)));
    }

    @ParameterizedTest
    @MethodSource("operations")
    void consumptionAndReinsertionDuringCallbackPreserveNewInsertion(
            QueueImplementation implementation, BulkRemoval operation)
            throws Exception {
        checkSnapshotRemoval(implementation, operation, false);
    }

    @ParameterizedTest
    @MethodSource("operations")
    void clearAndReinsertionDuringCallbackPreserveNewInsertion(
            QueueImplementation implementation, BulkRemoval operation)
            throws Exception {
        checkSnapshotRemoval(implementation, operation, true);
    }

    private static void checkSnapshotRemoval(QueueImplementation implementation,
                                             BulkRemoval operation, boolean clear) throws Exception {
        var subject = implementation.create(3, Element::key);
        var queue = subject.queue();
        Element first = new Element(1, "captured and reinserted");
        Element second = new Element(2, "captured tail");
        Element added = new Element(3, "outside snapshot");
        queue.addAll(List.of(first, second));
        var gate = new CallbackGate();
        var bulkResult = new FutureTask<Boolean>(() ->
                removeSnapshot(queue, operation, List.of(first, second), gate));
        var changeResult = new FutureTask<Void>(() -> {
            if (clear) {
                queue.clear();
            } else {
                assertSame(first, queue.poll());
            }
            assertTrue(queue.offer(first), "the exact captured object must be reinserted");
            assertTrue(queue.offer(added));
            assertContents(queue, clear ? List.of(first, added) : List.of(second, first, added));
            return null;
        });
        Thread bulk = Thread.ofVirtual().name("bulk-snapshot-" + operation).unstarted(bulkResult);
        Thread changer = Thread.ofVirtual().name("snapshot-external-change").unstarted(changeResult);
        bulk.start();
        try {
            assertTrue(gate.firstVisited.await(BOUND_SECONDS, TimeUnit.SECONDS),
                    "bulk operation did not reach its first callback");
            changer.start();
            // The callback remains paused: other threads must be able to change the queue.
            changeResult.get(BOUND_SECONDS, TimeUnit.SECONDS);
            gate.resume.countDown();
            assertEquals(!clear, bulkResult.get(BOUND_SECONDS, TimeUnit.SECONDS),
                    "only a live removal by this operation counts as a change");

            // Both captured elements are visited even if clear removed them meanwhile.
            // A still-queued second insertion is removed; the new first insertion survives.
            assertIdentities(List.of(first, second), gate.visited);
            assertContents(queue, List.of(first, added));
            assertEquals(1, queue.remainingCapacity());
            assertSame(first, subject.offerOrGet(new Element(1, "lookup")));
            assertSame(added, subject.offerOrGet(new Element(3, "lookup")));
            assertTrue(queue.offer(second), "the removed tail key must be reusable immediately");
            assertEquals(0, queue.remainingCapacity());
            assertSame(first, queue.poll());
            assertSame(added, queue.poll());
            assertSame(second, queue.poll());
            assertNull(queue.poll());
        } finally {
            gate.resume.countDown();
            bulk.interrupt();
            changer.interrupt();
            bulk.join(TimeUnit.SECONDS.toMillis(BOUND_SECONDS));
            changer.join(TimeUnit.SECONDS.toMillis(BOUND_SECONDS));
            assertFalse(bulk.isAlive(), "bulk operation survived cleanup");
            assertFalse(changer.isAlive(), "external change survived cleanup");
        }
    }

    private static boolean removeSnapshot(BlockingQueue<Element> queue,
                                       BulkRemoval operation, List<Element> captured,
                                       CallbackGate gate) {
        if (operation == BulkRemoval.REMOVE_IF) {
            return queue.removeIf(element -> {
                gate.visit(element);
                return true;
            });
        } else {
            List<Element> members = operation == BulkRemoval.REMOVE_ALL ? captured : List.of();
            Collection<Element> membership = new AbstractCollection<>() {
                @Override public Iterator<Element> iterator() { return members.iterator(); }
                @Override public int size() { return members.size(); }
                @Override public boolean contains(Object element) {
                    gate.visit((Element) element);
                    return members.contains(element);
                }
            };
            if (operation == BulkRemoval.REMOVE_ALL) {
                return queue.removeAll(membership);
            } else {
                return queue.retainAll(membership);
            }
        }
    }

    private static final class CallbackGate {
        private final CountDownLatch firstVisited = new CountDownLatch(1);
        private final CountDownLatch resume = new CountDownLatch(1);
        private final List<Element> visited = new ArrayList<>();

        void visit(Element element) {
            visited.add(element);
            if (visited.size() == 1) {
                firstVisited.countDown();
                try {
                    assertTrue(resume.await(3 * BOUND_SECONDS, TimeUnit.SECONDS),
                            "callback was not released");
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("callback interrupted", failure);
                }
            }
        }
    }

    private static void assertContents(Collection<Element> queue, List<Element> expected) {
        assertEquals(expected.size(), queue.size());
        assertIdentities(expected, new ArrayList<>(queue));
    }

    private static void assertIdentities(List<Element> expected, List<Element> actual) {
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertSame(expected.get(i), actual.get(i), "FIFO identity at index " + i);
        }
    }
}
