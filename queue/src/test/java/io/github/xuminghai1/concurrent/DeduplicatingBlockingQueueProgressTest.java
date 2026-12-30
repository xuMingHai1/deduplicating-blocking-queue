package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.AbstractCollection;
import java.util.ArrayList;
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

/** Directed histories for producer progress when capacity or key membership changes. */
final class DeduplicatingBlockingQueueProgressTest {
    private static final long TIMEOUT_SECONDS = 5L;

    private record Element(int key, String submission) {}

    private enum Completion { PUT_RETURNED, OFFER_INSERTED, OFFER_DUPLICATE, INTERRUPTED }

    private record Result(Completion completion, boolean interruptFlag) {}

    private record Producer(Thread thread, FutureTask<Result> result) {}

    private record ProducerWaiters(ReentrantLock lock, Condition condition) {}

    @Test
    void failedDrainReleasesTwoSlotsForDistinctKeysAndTheirDuplicate() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Element>(3, Element::key);
        Element head = new Element(0, "head");
        Element middle = new Element(1, "middle");
        Element tail = new Element(2, "tail");
        queue.addAll(List.of(head, middle, tail));
        Element first = new Element(7, "first");
        Element other = new Element(8, "other");
        Element duplicate = new Element(7, "duplicate");
        var failure = new IllegalStateException("third transfer failed");
        var target = new ArrayList<Element>() {
            @Override public boolean add(Element value) {
                if (size() == 2) {
                    assertSame(tail, value);
                    throw failure;
                }
                return super.add(value);
            }
        };
        ProducerWaiters waiters = producerWaiters(queue);
        List<Producer> producers = new ArrayList<>();
        try {
            for (Element value : List.of(first, other, duplicate)) {
                producers.add(startProducer(queue, value, true));
                awaitConditionWaiters(waiters, producers.size());
            }
            assertSame(failure, assertThrows(IllegalStateException.class, () -> queue.drainTo(target)));
            assertEquals(List.of(head, middle), target);

            // No further dequeue or producer signal while awaiting progress.
            Result a = producers.get(0).result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            Result b = producers.get(1).result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            Result c = producers.get(2).result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            boolean firstWon = a.completion() == Completion.OFFER_INSERTED;
            assertCompleted(a, true, firstWon);
            assertCompleted(b, true, true);
            assertCompleted(c, true, !firstWon);

            assertEquals(0, queue.remainingCapacity());
            assertSame(tail, queue.poll());
            Element canonical = firstWon ? first : duplicate;
            Element next = queue.poll();
            assertTrue(next == canonical || next == other);
            assertSame(next == canonical ? other : canonical, queue.poll());
            assertTrue(queue.isEmpty());
        } finally {
            stopProducers(producers);
        }
    }

    @Test
    void partialDrainFailureReleasesCapacityAndCompletesDuplicateWaiters() throws Exception {
        for (boolean firstTimed : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Element>(2, Element::key);
            Element removed = new Element(0, "original head");
            Element remaining = new Element(1, "original tail");
            Element firstValue = new Element(7, "first producer");
            Element secondValue = new Element(7, "second producer");
            queue.add(removed);
            queue.add(remaining);
            ProducerWaiters waiters = producerWaiters(queue);
            List<Producer> producers = new ArrayList<>();
            List<Element> transferred = new ArrayList<>();
            var failure = new IllegalStateException("expected target failure");
            var target = new AbstractCollection<Element>() {
                @Override public Iterator<Element> iterator() { return transferred.iterator(); }
                @Override public int size() { return transferred.size(); }
                @Override public boolean add(Element element) {
                    if (!transferred.isEmpty()) {
                        throw failure;
                    }
                    return transferred.add(element);
                }
            };
            try {
                Producer first = startProducer(queue, firstValue, firstTimed);
                producers.add(first);
                awaitConditionWaiters(waiters, 1);
                Producer second = startProducer(queue, secondValue, !firstTimed);
                producers.add(second);
                awaitConditionWaiters(waiters, 2);

                assertSame(failure, assertThrows(IllegalStateException.class,
                        () -> queue.drainTo(target)));
                // No further dequeue: the released slot must admit the first
                // producer and admission must let the equal-key waiter finish.
                assertCompleted(first.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                        firstTimed, true);
                assertCompleted(second.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                        !firstTimed, false);
                assertEquals(List.of(removed), transferred);
                assertSame(removed, transferred.getFirst());
                List<Element> snapshot = new ArrayList<>(queue);
                assertEquals(2, snapshot.size());
                assertSame(remaining, snapshot.get(0));
                assertSame(firstValue, snapshot.get(1));
                assertSame(firstValue, queue.offerOrGet(new Element(7, "lookup")));
                assertSame(remaining, queue.poll());
                assertSame(firstValue, queue.poll());
                assertTrue(queue.isEmpty());
            } finally {
                stopProducers(producers);
            }
        }
    }

    @Test
    void duplicateWaiterCompletesBehindDifferentKeyWhenRefillMakesQueueFull() throws Exception {
        for (boolean firstTimed : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Element>(1, Element::key);
            Element original = new Element(0, "original");
            Element firstValue = new Element(7, "first A");
            Element otherValue = new Element(8, "B");
            Element duplicateValue = new Element(7, "second A");
            queue.add(original);
            ProducerWaiters waiters = producerWaiters(queue);
            List<Producer> producers = new ArrayList<>();
            try {
                Producer first = startProducer(queue, firstValue, firstTimed);
                producers.add(first);
                awaitConditionWaiters(waiters, 1);
                Producer other = startProducer(queue, otherValue, true);
                producers.add(other);
                awaitConditionWaiters(waiters, 2);
                Producer duplicate = startProducer(queue, duplicateValue, !firstTimed);
                producers.add(duplicate);
                awaitConditionWaiters(waiters, 3);

                assertTrue(waiters.lock().tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                try {
                    // Check the capacity signal before the first waiter can refill the queue.
                    assertSame(original, queue.poll());
                    assertTrue(waiters.lock().hasQueuedThread(first.thread()));
                    assertEquals(2, waiters.lock().getWaitQueueLength(waiters.condition()));
                } finally {
                    waiters.lock().unlock();
                }

                assertCompleted(first.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS), firstTimed, true);
                assertSame(firstValue, queue.peek());
                // Waking only B on admission would leave the second A asleep.
                assertCompleted(duplicate.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS), !firstTimed, false);
                assertFalse(other.result().isDone());
                assertEquals(0, queue.remainingCapacity());
                assertSame(firstValue, queue.offerOrGet(duplicateValue));
                assertSame(firstValue, queue.poll());
                assertCompleted(other.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS), true, true);
                assertSame(otherValue, queue.poll());
                assertTrue(queue.isEmpty());
            } finally {
                stopProducers(producers);
            }
        }
    }

    @Test
    void interruptBeforeSignalLeavesCapacityForHealthyProducer() throws Exception {
        for (boolean firstTimed : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Element>(1, Element::key);
            Element original = new Element(0, "original");
            Element cancelled = new Element(7, "interrupted producer");
            Element healthy = new Element(7, "healthy producer");
            queue.add(original);
            ProducerWaiters waiters = producerWaiters(queue);
            List<Producer> producers = new ArrayList<>();
            try {
                Producer first = startProducer(queue, cancelled, firstTimed);
                producers.add(first);
                awaitConditionWaiters(waiters, 1);
                Producer second = startProducer(queue, healthy, !firstTimed);
                producers.add(second);
                awaitConditionWaiters(waiters, 2);

                assertTrue(waiters.lock().tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                try {
                    first.thread().interrupt();
                    // Wait for cancellation on notFull before freeing the only slot.
                    // The outer lock prevents either producer from resuming yet.
                    awaitConditionWaiters(waiters, 1);
                    assertSame(original, queue.poll());
                    assertTrue(waiters.lock().hasQueuedThread(second.thread()),
                            "dequeue did not signal the surviving producer");
                } finally {
                    waiters.lock().unlock();
                }

                assertEquals(new Result(Completion.INTERRUPTED, false),
                        first.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                assertCompleted(second.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS), !firstTimed, true);
                assertSame(healthy, queue.offerOrGet(cancelled));
                assertSame(healthy, queue.poll());
                assertTrue(queue.isEmpty());
            } finally {
                stopProducers(producers);
            }
        }
    }

    @Test
    void interruptAfterSignalDoesNotStrandDuplicateWaiter() throws Exception {
        for (boolean firstTimed : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Element>(1, Element::key);
            Element original = new Element(0, "original");
            Element firstValue = new Element(7, "interrupted producer");
            Element secondValue = new Element(7, "healthy producer");
            queue.add(original);
            ProducerWaiters waiters = producerWaiters(queue);
            List<Producer> producers = new ArrayList<>();
            try {
                Producer first = startProducer(queue, firstValue, firstTimed);
                producers.add(first);
                awaitConditionWaiters(waiters, 1);
                Producer second = startProducer(queue, secondValue, !firstTimed);
                producers.add(second);
                awaitConditionWaiters(waiters, 2);

                assertTrue(waiters.lock().tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                        "could not acquire producer lock for directed interruption");
                try {
                    // afterDequeue reenters this lock and signals the first
                    // condition waiter; the outer hold prevents reacquisition.
                    assertSame(original, queue.poll());
                    assertTrue(waiters.lock().hasQueuedThread(first.thread()),
                            "first producer was not transferred to the lock queue");
                    assertEquals(1, waiters.lock().getWaitQueueLength(waiters.condition()));
                    first.thread().interrupt();
                } finally {
                    waiters.lock().unlock();
                }

                Result firstResult = first.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                Result secondResult = second.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                Element canonical;
                if (firstResult.completion() == Completion.INTERRUPTED) {
                    assertFalse(firstResult.interruptFlag(),
                            "InterruptedException must clear the interrupt status");
                    assertCompleted(secondResult, !firstTimed, true);
                    canonical = secondValue;
                } else {
                    // A Condition may let the already-delivered signal win;
                    // normal completion must preserve the interrupt status.
                    assertEquals(firstTimed ? Completion.OFFER_INSERTED : Completion.PUT_RETURNED,
                            firstResult.completion());
                    assertTrue(firstResult.interruptFlag(), "interrupt status was lost");
                    assertCompleted(secondResult, !firstTimed, false);
                    canonical = firstValue;
                }
                // Both futures completed before consuming the sole queued item.
                assertEquals(1, queue.size());
                assertSame(canonical, queue.peek());
                assertSame(canonical, queue.offerOrGet(new Element(7, "lookup")));
                assertSame(canonical, queue.poll());
                assertTrue(queue.isEmpty());
            } finally {
                stopProducers(producers);
            }
        }
    }

    private static Producer startProducer(DeduplicatingBlockingQueue<Element> queue,
                                          Element element, boolean timed) {
        var result = new FutureTask<Result>(() -> {
            try {
                Completion completion;
                if (timed) {
                    // The test observes completion within five seconds; this
                    // generous operation timeout cannot masquerade as progress.
                    completion = queue.offer(element, 1, TimeUnit.DAYS)
                            ? Completion.OFFER_INSERTED : Completion.OFFER_DUPLICATE;
                } else {
                    queue.put(element);
                    completion = Completion.PUT_RETURNED;
                }
                return new Result(completion, Thread.currentThread().isInterrupted());
            } catch (InterruptedException expected) {
                return new Result(Completion.INTERRUPTED, Thread.currentThread().isInterrupted());
            }
        });
        return new Producer(Thread.ofVirtual().start(result), result);
    }

    private static void assertCompleted(Result result, boolean timed, boolean inserted) {
        assertEquals(timed ? (inserted ? Completion.OFFER_INSERTED : Completion.OFFER_DUPLICATE)
                : Completion.PUT_RETURNED, result.completion());
        assertFalse(result.interruptFlag(), "healthy producer was interrupted");
    }

    private static ProducerWaiters producerWaiters(DeduplicatingBlockingQueue<?> queue)
            throws ReflectiveOperationException {
        Field lock = DeduplicatingBlockingQueue.class.getDeclaredField("putLock");
        Field condition = DeduplicatingBlockingQueue.class.getDeclaredField("notFull");
        lock.setAccessible(true);
        condition.setAccessible(true);
        return new ProducerWaiters((ReentrantLock) lock.get(queue), (Condition) condition.get(queue));
    }

    private static void awaitConditionWaiters(ProducerWaiters waiters, int expected)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        for (;;) {
            long remaining = deadline - System.nanoTime();
            assertTrue(remaining > 0L, "producer condition waiter count never reached " + expected);
            assertTrue(waiters.lock().tryLock(remaining, TimeUnit.NANOSECONDS),
                    "producer lock did not become available");
            try {
                if (waiters.lock().getWaitQueueLength(waiters.condition()) == expected) {
                    return;
                }
            } finally {
                waiters.lock().unlock();
            }
            // Poll an observed condition predicate, never infer readiness from
            // elapsed time or a thread's generic WAITING state.
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1L));
        }
    }

    private static void stopProducers(List<Producer> producers) throws InterruptedException {
        for (Producer producer : producers) {
            producer.thread().interrupt();
        }
        List<Thread> survivors = new ArrayList<>();
        for (Producer producer : producers) {
            producer.thread().join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            if (producer.thread().isAlive()) {
                survivors.add(producer.thread());
            }
        }
        assertTrue(survivors.isEmpty(), "producer threads failed to terminate: " + survivors);
    }
}
