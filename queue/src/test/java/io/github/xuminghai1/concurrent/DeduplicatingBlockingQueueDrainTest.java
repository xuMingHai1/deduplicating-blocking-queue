package io.github.xuminghai1.concurrent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Drain publication must preserve insertions completed during target callbacks. */
final class DeduplicatingBlockingQueueDrainTest {
    private static final long BOUND_SECONDS = 5L;

    private record Element(int key, String value) { }
    private enum TargetResult { SUCCESS, FAILURE }

    @ParameterizedTest
    @EnumSource(TargetResult.class)
    void concurrentInsertionSurvivesDrainPublication(TargetResult result) throws Exception {
        checkOverlappingDrain(result, false);
    }

    @ParameterizedTest
    @EnumSource(TargetResult.class)
    void closeCanCompleteBeforeDrainTargetReturns(TargetResult result) throws Exception {
        checkOverlappingDrain(result, true);
    }

    private static void checkOverlappingDrain(TargetResult result, boolean close) throws Exception {
        var queue = new DeduplicatingBlockingQueue<Element>(3, Element::key);
        Element first = new Element(1, "original head");
        Element second = new Element(2, "original tail");
        Element appended = new Element(3, "concurrent insertion");
        // Advance the ring before setting up the history, so the drain crosses its end.
        for (int i = 0; i < 2; i++) {
            Element primer = new Element(-1, "primer");
            assertTrue(queue.offer(primer));
            assertSame(primer, queue.poll());
        }
        queue.addAll(List.of(first, second));
        var target = new PausedTarget(result);
        var drainResult = new FutureTask<Void>(() -> {
            if (result == TargetResult.SUCCESS) {
                assertEquals(2, queue.drainTo(target),
                        "drain must stop at its original limit, before the appended item");
            } else {
                assertSame(target.failure, assertThrows(IllegalStateException.class,
                        () -> queue.drainTo(target)));
            }
            return null;
        });
        var producerResult = new FutureTask<Void>(() -> {
            // add(head) returned, but the batch has not published its removal yet.
            assertEquals(2, queue.size());
            assertEquals(1, queue.remainingCapacity());
            assertSame(first, queue.offerOrGet(new Element(1, "overlapping duplicate")));
            assertTrue(queue.offer(appended));
            assertEquals(3, queue.size());
            assertEquals(0, queue.remainingCapacity());
            assertFalse(queue.offer(new Element(4, "full during drain")));
            if (close) {
                queue.closeForInsertions();
                assertTrue(queue.isClosedForInsertions());
                assertThrows(RejectedExecutionException.class,
                        () -> queue.offer(new Element(3, "closed duplicate")));
            }
            return null;
        });
        Thread drainer = Thread.ofVirtual().name("drain-target-" + result).unstarted(drainResult);
        Thread producer = Thread.ofVirtual().name("drain-overlapping-producer").unstarted(producerResult);
        drainer.start();
        try {
            assertTrue(target.secondEntered.await(BOUND_SECONDS, TimeUnit.SECONDS),
                    "drain did not reach its second target callback");
            assertSame(first, target.accepted.getFirst());
            producer.start();
            // The target is still paused: insertion and optional close must finish first.
            producerResult.get(BOUND_SECONDS, TimeUnit.SECONDS);
            target.resume.countDown();
            drainResult.get(BOUND_SECONDS, TimeUnit.SECONDS);

            assertIdentities(List.of(first, second), target.visited);
            assertIdentities(result == TargetResult.SUCCESS ? List.of(first, second)
                    : List.of(first), target.accepted);
            List<Element> remaining = result == TargetResult.SUCCESS ? List.of(appended)
                    : List.of(second, appended);
            assertIdentities(remaining, new ArrayList<>(queue));
            assertEquals(remaining.size(), queue.size());
            assertEquals(3 - remaining.size(), queue.remainingCapacity());
            assertEquals(close, queue.isClosedForInsertions());
            if (!close) {
                assertSame(appended, queue.offerOrGet(new Element(3, "lookup")));
                if (result == TargetResult.FAILURE) {
                    assertSame(second, queue.offerOrGet(new Element(2, "failed transfer lookup")));
                }
                assertTrue(queue.offer(first), "successfully transferred key must be reusable");
            } else {
                assertThrows(RejectedExecutionException.class, () -> queue.offer(first));
            }
            for (Element element : remaining) {
                assertSame(element, queue.poll());
            }
            if (!close) {
                assertSame(first, queue.poll());
            }
            assertNull(queue.poll());
            assertEquals(3, queue.remainingCapacity());
        } finally {
            target.resume.countDown();
            drainer.interrupt();
            producer.interrupt();
            drainer.join(TimeUnit.SECONDS.toMillis(BOUND_SECONDS));
            producer.join(TimeUnit.SECONDS.toMillis(BOUND_SECONDS));
            assertFalse(drainer.isAlive(), "drain survived cleanup");
            assertFalse(producer.isAlive(), "producer survived cleanup");
        }
    }

    private static final class PausedTarget extends AbstractCollection<Element> {
        private final TargetResult result;
        private final CountDownLatch secondEntered = new CountDownLatch(1);
        private final CountDownLatch resume = new CountDownLatch(1);
        private final List<Element> visited = new ArrayList<>();
        private final List<Element> accepted = new ArrayList<>();
        private final IllegalStateException failure = new IllegalStateException("target failure");

        private PausedTarget(TargetResult result) { this.result = result; }

        @Override public Iterator<Element> iterator() { return accepted.iterator(); }
        @Override public int size() { return accepted.size(); }

        @Override public boolean add(Element element) {
            visited.add(element);
            if (visited.size() == 2) {
                secondEntered.countDown();
                try {
                    assertTrue(resume.await(3 * BOUND_SECONDS, TimeUnit.SECONDS),
                            "target callback was not released");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("target callback interrupted", interrupted);
                }
                if (result == TargetResult.FAILURE) {
                    throw failure;
                }
            }
            return accepted.add(element);
        }
    }

    private static void assertIdentities(List<Element> expected, List<Element> actual) {
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertSame(expected.get(i), actual.get(i), "FIFO identity at index " + i);
        }
    }
}
