package io.github.xuminghai1.concurrent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Field;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.*;

/** Directed waiting histories, shared without assuming equal concurrent return order. */
final class DeduplicatingBlockingQueueReferenceBlockingTest {
    private record Item(int key, int submission) { }
    private record Worker<T>(Thread thread, FutureTask<T> result) {
        T await() throws Exception { return result.get(5, TimeUnit.SECONDS); }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void partialDrainWakesBothSameKeyProducers(QueueImplementation implementation) throws Exception {
        var subject = implementation.<Item>create(2, Item::key);
        var queue = subject.queue();
        Item head = new Item(0, 0), tail = new Item(1, 1);
        Item first = new Item(7, 2), second = new Item(7, 3);
        queue.addAll(List.of(head, tail));
        var workers = new ArrayList<Worker<?>>();
        try {
            Worker<Void> put = start(workers, () -> { queue.put(first); return null; });
            awaitWaiters(queue, true, 1);
            Worker<Boolean> offer = start(workers, () -> queue.offer(second, 1, TimeUnit.DAYS));
            awaitWaiters(queue, true, 2);
            var accepted = new ArrayList<Item>();
            var failure = new IllegalStateException("target failed");
            var target = new AbstractCollection<Item>() {
                @Override public Iterator<Item> iterator() { return accepted.iterator(); }
                @Override public int size() { return accepted.size(); }
                @Override public boolean add(Item item) {
                    if (!accepted.isEmpty()) throw failure;
                    return accepted.add(item);
                }
            };
            assertSame(failure, assertThrows(IllegalStateException.class, () -> queue.drainTo(target)));
            put.await();
            boolean timedInserted = offer.await();
            assertSame(head, accepted.getFirst());
            assertEquals(2, queue.size());
            assertEquals(0, queue.remainingCapacity());
            Item canonical = subject.offerOrGet(new Item(7, 99));
            assertSame(timedInserted ? second : first, canonical);
            assertSame(tail, queue.poll());
            assertSame(canonical, queue.poll());
            assertTrue(queue.isEmpty());
        } finally {
            stop(workers);
        }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void eachInsertionReleasesAWaitingConsumer(QueueImplementation implementation) throws Exception {
        var queue = implementation.<Item>create(2, Item::key).queue();
        var workers = new ArrayList<Worker<?>>();
        Item first = new Item(1, 1), second = new Item(2, 2);
        try {
            Worker<Item> take = start(workers, queue::take);
            awaitWaiters(queue, false, 1);
            Worker<Item> poll = start(workers, () -> queue.poll(1, TimeUnit.DAYS));
            awaitWaiters(queue, false, 2);
            queue.put(first);
            queue.put(second);
            Item taken = take.await(), polled = poll.await();
            assertTrue((taken == first && polled == second) || (taken == second && polled == first));
            assertTrue(queue.isEmpty());
            assertEquals(2, queue.remainingCapacity());
        } finally {
            stop(workers);
        }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void clearAndIteratorRemovalReleaseCapacity(QueueImplementation implementation) throws Exception {
        for (boolean iteratorRemoval : new boolean[]{false, true}) {
            var queue = implementation.<Item>create(1, Item::key).queue();
            Item original = new Item(1, 1), replacement = new Item(2, 2);
            queue.add(original);
            var workers = new ArrayList<Worker<?>>();
            try {
                Worker<Void> put = start(workers, () -> { queue.put(replacement); return null; });
                awaitWaiters(queue, true, 1);
                if (iteratorRemoval) {
                    Iterator<Item> iterator = queue.iterator();
                    assertSame(original, iterator.next());
                    iterator.remove();
                } else {
                    queue.clear();
                }
                put.await();
                assertSame(replacement, queue.poll());
                assertTrue(queue.isEmpty());
            } finally {
                stop(workers);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void closeRejectsWaitingProducersButDoesNotTerminateEmptyConsumers(QueueImplementation implementation)
            throws Exception {
        var subject = implementation.<Item>create(1, Item::key);
        var queue = subject.queue();
        Item first = new Item(0, 0), next = new Item(1, 1);
        queue.add(first);
        var workers = new ArrayList<Worker<?>>();
        try {
            Worker<Void> put = start(workers, () -> {
                assertThrows(RejectedExecutionException.class, () -> queue.put(next));
                return null;
            });
            Worker<Void> offer = start(workers, () -> {
                assertThrows(RejectedExecutionException.class,
                        () -> queue.offer(next, 1, TimeUnit.DAYS));
                return null;
            });
            awaitWaiters(queue, true, 2);
            subject.closeForInsertions();
            put.await();
            offer.await();
            assertSame(first, queue.take());
            Worker<Boolean> consumer = start(workers, () -> {
                assertThrows(InterruptedException.class, queue::take);
                return Thread.currentThread().isInterrupted();
            });
            awaitWaiters(queue, false, 1);
            consumer.thread.interrupt();
            assertFalse(consumer.await());
        } finally {
            stop(workers);
        }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void interruptedWaitersLeaveQueueUsable(QueueImplementation implementation) throws Exception {
        for (boolean producer : new boolean[]{false, true}) {
            for (boolean timed : new boolean[]{false, true}) {
                var queue = implementation.<Item>create(1, Item::key).queue();
                Item original = new Item(0, 0), next = new Item(1, 1);
                if (producer) queue.add(original);
                var workers = new ArrayList<Worker<?>>();
                try {
                    Worker<Boolean> blocked = start(workers, () -> {
                        assertThrows(InterruptedException.class, () -> {
                            if (producer) {
                                if (timed) queue.offer(next, 1, TimeUnit.DAYS);
                                else queue.put(next);
                            } else {
                                if (timed) queue.poll(1, TimeUnit.DAYS);
                                else queue.take();
                            }
                        });
                        return Thread.currentThread().isInterrupted();
                    });
                    awaitWaiters(queue, producer, 1);
                    blocked.thread.interrupt();
                    assertFalse(blocked.await());
                    if (producer) assertSame(original, queue.poll());
                    assertTrue(queue.isEmpty());
                    queue.put(next);
                    assertSame(next, queue.take());
                } finally {
                    stop(workers);
                }
            }
        }
    }

    private static <T> Worker<T> start(List<Worker<?>> workers, Callable<T> action) {
        var result = new FutureTask<>(action);
        var worker = new Worker<>(Thread.ofVirtual().start(result), result);
        workers.add(worker);
        return worker;
    }

    private static void stop(List<Worker<?>> workers) throws InterruptedException {
        for (Worker<?> worker : workers) worker.thread.interrupt();
        for (Worker<?> worker : workers) {
            worker.thread.join(5_000);
            assertFalse(worker.thread.isAlive(), "worker survived cleanup");
        }
    }

    private static void awaitWaiters(Object queue, boolean producers, int count) throws Exception {
        String lockName = queue instanceof LinkedHashMapDeduplicatingBlockingQueue<?>
                ? "lock" : (producers ? "putLock" : "takeLock");
        ReentrantLock lock = (ReentrantLock) field(queue, lockName);
        Condition condition = (Condition) field(queue, producers ? "notFull" : "notEmpty");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            if (lock.tryLock(100, TimeUnit.MILLISECONDS)) {
                try {
                    if (lock.getWaitQueueLength(condition) == count) return;
                } finally {
                    lock.unlock();
                }
            }
            LockSupport.parkNanos(100_000);
        } while (System.nanoTime() < deadline);
        fail("expected " + count + " waiters on " + (producers ? "notFull" : "notEmpty"));
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }
}
