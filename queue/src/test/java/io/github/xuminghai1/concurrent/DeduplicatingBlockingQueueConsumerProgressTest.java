package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Directed consumer histories; readiness is observed under the condition lock. */
final class DeduplicatingBlockingQueueConsumerProgressTest {
    private static final long TIMEOUT_SECONDS = 5L;

    private record Element(int key) {}

    private record Result(Element element, boolean interrupted, boolean interruptFlag) {}

    private record Consumer(Thread thread, FutureTask<Result> result) {}

    private record QueueLocks(ReentrantLock put, ReentrantLock take, Condition notEmpty) {
        void lockBoth() throws InterruptedException {
            assertTrue(put.tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS), "producer lock unavailable");
            boolean acquired = false;
            try {
                acquired = take.tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                assertTrue(acquired, "consumer lock unavailable");
            } finally {
                if (!acquired) {
                    put.unlock();
                }
            }
        }

        void unlockBoth() {
            take.unlock();
            put.unlock();
        }
    }

    @Test
    void clearedSignalRecipientWaitsAgainForLaterInsertion() throws Exception {
        for (boolean timed : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Element>(1);
            Element removed = new Element(1);
            Element replacement = new Element(1);
            QueueLocks locks = queueLocks(queue);
            List<Consumer> consumers = new ArrayList<>();
            try {
                Consumer consumer = startConsumer(queue, timed);
                consumers.add(consumer);
                awaitConditionWaiters(locks, 1);
                locks.lockBoth();
                try {
                    assertTrue(queue.offer(removed));
                    assertTrue(locks.take().hasQueuedThread(consumer.thread()));
                    assertEquals(0, locks.take().getWaitQueueLength(locks.notEmpty()));
                    queue.clear();
                    assertEquals(1, queue.remainingCapacity());
                } finally {
                    locks.unlockBoth();
                }
                // A signal is not a reservation: observe a second actual wait,
                // rather than inferring it from a delay or an unfinished Future.
                awaitConditionWaiters(locks, 1);
                assertFalse(consumer.result().isDone());
                assertTrue(queue.isEmpty());
                assertTrue(queue.offer(replacement));
                assertConsumed(consumer.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                        replacement, false);
                assertTrue(queue.isEmpty());
                assertEquals(1, queue.remainingCapacity());
                assertNull(queue.poll());
                assertSame(removed, queue.offerOrGet(removed));
                assertSame(removed, queue.poll());
            } finally {
                stopConsumers(consumers);
            }
        }
    }

    @Test
    void failedOfferAllWakesConsumerForPublishedPrefix() throws Exception {
        for (boolean firstTimed : new boolean[]{false, true}) {
            checkFailedBatch(firstTimed, List.of(new Element(1)));
        }
    }

    @Test
    void failedOfferAllPreservesFirstWakeupAcrossLaterInsertions() throws Exception {
        for (boolean firstTimed : new boolean[]{false, true}) {
            checkFailedBatch(firstTimed, List.of(new Element(1), new Element(2)));
        }
    }

    private static void checkFailedBatch(boolean firstTimed, List<Element> prefix) throws Exception {
        Element failing = new Element(3);
        var failure = new IllegalStateException("key comparison");
        Object collidingKey = new Object() {
            @Override public int hashCode() { return prefix.getFirst().key(); }
            @Override public boolean equals(Object other) { throw failure; }
        };
        var batch = new ArrayList<>(prefix);
        batch.add(failing);
        var queue = new DeduplicatingBlockingQueue<Element>(batch.size(),
                element -> element == failing ? collidingKey : element.key());
        QueueLocks locks = queueLocks(queue);
        List<Consumer> consumers = new ArrayList<>();
        try {
            for (int i = 0; i < prefix.size(); i++) {
                consumers.add(startConsumer(queue, i == 0 ? firstTimed : !firstTimed));
                awaitConditionWaiters(locks, i + 1);
            }
            // Observe the transfer before any consumer can relay the signal.
            locks.lockBoth();
            try {
                assertSame(failure, assertThrows(IllegalStateException.class,
                        () -> queue.offerAll(batch)));
                assertTrue(locks.take().hasQueuedThread(consumers.getFirst().thread()),
                        "failed batch lost the empty-to-nonempty signal");
            } finally {
                locks.unlockBoth();
            }

            // No subsequent operation may supply a missing notification.
            for (int i = 0; i < prefix.size(); i++) {
                assertConsumed(consumers.get(i).result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                        prefix.get(i), false);
            }
            assertEquals(batch.size(), queue.remainingCapacity());
            assertNull(queue.poll());
        } finally {
            stopConsumers(consumers);
        }
    }

    @Test
    void oneEmptyTransitionReleasesBothConsumers() throws Exception {
        for (boolean firstTimed : new boolean[]{false, true}) {
            exerciseSignalChain(firstTimed, false);
        }
    }

    @Test
    void interruptAfterSignalDoesNotStrandRemainingElement() throws Exception {
        for (boolean firstTimed : new boolean[]{false, true}) {
            exerciseSignalChain(firstTimed, true);
        }
    }

    private static void exerciseSignalChain(boolean firstTimed, boolean interruptAfterSignal)
            throws Exception {
        var queue = new DeduplicatingBlockingQueue<Element>(2);
        Element head = new Element(1);
        Element tail = new Element(2);
        QueueLocks locks = queueLocks(queue);
        List<Consumer> consumers = new ArrayList<>();
        try {
            Consumer first = startConsumer(queue, firstTimed);
            consumers.add(first);
            awaitConditionWaiters(locks, 1);
            Consumer second = startConsumer(queue, !firstTimed);
            consumers.add(second);
            awaitConditionWaiters(locks, 2);

            // Preserve the production lock order while preventing consumers
            // from reacquiring takeLock between these two insertions.
            locks.lockBoth();
            try {
                assertTrue(queue.offer(head));
                assertTrue(queue.offer(tail));
                assertTrue(locks.take().hasQueuedThread(first.thread()),
                        "first consumer was not transferred to the lock queue");
                assertEquals(1, locks.take().getWaitQueueLength(locks.notEmpty()));
                if (interruptAfterSignal) {
                    first.thread().interrupt();
                }
            } finally {
                locks.unlockBoth();
            }

            // No further insertions or removals may supply a missing signal.
            Result firstResult = first.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            Result secondResult = second.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (firstResult.interrupted()) {
                assertTrue(interruptAfterSignal, "healthy consumer was interrupted");
                assertInterrupted(firstResult);
                assertConsumed(secondResult, head, false);
                assertEquals(1, queue.size());
                assertSame(tail, queue.poll());
            } else {
                // Condition implementations may let a delivered signal win.
                assertConsumed(firstResult, head, interruptAfterSignal);
                assertConsumed(secondResult, tail, false);
            }
            assertTrue(queue.isEmpty());
            assertEquals(2, queue.remainingCapacity());
            assertNull(queue.poll());
            if (interruptAfterSignal) {
                System.out.println("Consumer interrupt after signal: first="
                        + (firstTimed ? "timed poll" : "take") + ", outcome="
                        + (firstResult.interrupted() ? "InterruptedException" : "consumed with interrupt"));
            }
        } finally {
            stopConsumers(consumers);
        }
    }

    @Test
    void interruptBeforeSignalLeavesElementForHealthyConsumer() throws Exception {
        for (boolean firstTimed : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Element>(1);
            Element head = new Element(1);
            QueueLocks locks = queueLocks(queue);
            List<Consumer> consumers = new ArrayList<>();
            try {
                Consumer first = startConsumer(queue, firstTimed);
                consumers.add(first);
                awaitConditionWaiters(locks, 1);
                Consumer second = startConsumer(queue, !firstTimed);
                consumers.add(second);
                awaitConditionWaiters(locks, 2);

                locks.lockBoth();
                try {
                    first.thread().interrupt();
                    // Observe cancellation's transfer before making an item
                    // available, so this history cannot take the signal-wins path.
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
                    while (!locks.take().hasQueuedThread(first.thread())) {
                        assertTrue(System.nanoTime() < deadline, "cancellation did not transfer waiter");
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1L));
                    }
                    assertEquals(1, locks.take().getWaitQueueLength(locks.notEmpty()));
                    assertTrue(queue.offer(head));
                    assertTrue(locks.take().hasQueuedThread(second.thread()),
                            "healthy consumer did not receive insertion signal");
                } finally {
                    locks.unlockBoth();
                }

                assertInterrupted(first.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                assertConsumed(second.result().get(TIMEOUT_SECONDS, TimeUnit.SECONDS), head, false);
                assertTrue(queue.isEmpty());
                assertEquals(1, queue.remainingCapacity());
            } finally {
                stopConsumers(consumers);
            }
        }
    }

    private static Consumer startConsumer(DeduplicatingBlockingQueue<Element> queue, boolean timed) {
        var result = new FutureTask<Result>(() -> {
            try {
                // A one-day operation timeout cannot be mistaken for progress
                // within the test's five-second completion deadline.
                Element element = timed ? queue.poll(1, TimeUnit.DAYS) : queue.take();
                return new Result(element, false, Thread.currentThread().isInterrupted());
            } catch (InterruptedException expected) {
                return new Result(null, true, Thread.currentThread().isInterrupted());
            }
        });
        return new Consumer(Thread.ofVirtual().start(result), result);
    }

    private static void assertConsumed(Result result, Element expected, boolean interruptFlag) {
        assertFalse(result.interrupted(), "consumer unexpectedly threw InterruptedException");
        assertSame(expected, result.element());
        assertEquals(interruptFlag, result.interruptFlag(), "wrong interrupt status");
    }

    private static void assertInterrupted(Result result) {
        assertTrue(result.interrupted(), "consumer did not throw InterruptedException");
        assertNull(result.element());
        assertFalse(result.interruptFlag(), "InterruptedException must clear interrupt status");
    }

    private static QueueLocks queueLocks(DeduplicatingBlockingQueue<?> queue)
            throws ReflectiveOperationException {
        Field put = DeduplicatingBlockingQueue.class.getDeclaredField("putLock");
        Field take = DeduplicatingBlockingQueue.class.getDeclaredField("takeLock");
        Field condition = DeduplicatingBlockingQueue.class.getDeclaredField("notEmpty");
        put.setAccessible(true);
        take.setAccessible(true);
        condition.setAccessible(true);
        return new QueueLocks((ReentrantLock) put.get(queue), (ReentrantLock) take.get(queue),
                (Condition) condition.get(queue));
    }

    private static void awaitConditionWaiters(QueueLocks locks, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        for (;;) {
            long remaining = deadline - System.nanoTime();
            assertTrue(remaining > 0L, "consumer condition waiter count never reached " + expected);
            assertTrue(locks.take().tryLock(remaining, TimeUnit.NANOSECONDS),
                    "consumer lock did not become available");
            try {
                if (locks.take().getWaitQueueLength(locks.notEmpty()) == expected) {
                    return;
                }
            } finally {
                locks.take().unlock();
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1L));
        }
    }

    private static void stopConsumers(List<Consumer> consumers) throws InterruptedException {
        for (Consumer consumer : consumers) {
            consumer.thread().interrupt();
        }
        List<Thread> survivors = new ArrayList<>();
        for (Consumer consumer : consumers) {
            consumer.thread().join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            if (consumer.thread().isAlive()) {
                survivors.add(consumer.thread());
            }
        }
        assertTrue(survivors.isEmpty(), "consumer threads failed to terminate: " + survivors);
    }
}
